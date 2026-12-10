package com.tidradio.h8link.usb

import android.content.Context
import android.hardware.usb.*
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Locale

/**
 * Native Android USB-C OTG Bootloader Flasher for TIDRADIO TD-H8 Gen 4 (JieLi BR23 / AC695N).
 *
 * Implements the exact USB Mass Storage BOT (Bulk-Only Transport) + JieLi UBOOT1.00 / LoaderV2
 * vendor SCSI protocol (`0xFB`/`0xFC`/`0xFD`), matching jluboottool.py bit-for-bit:
 *   - Uploads `assets/firmware/br23loader.bin` (11,264 B) to SRAM 0x00012000 in 512B chunks
 *   - Jumps to loader with arg 0x0001 (SPI0 NOR)
 *   - Verifies chip key == 0xF181 and SPI0 NOR online device
 *   - Strictly writes ONLY 0x005000..0x0BF000 (761,856 B) — NEVER touches uboot.boot (0x0000..0x4FFF)
 *     or VM/BTIF/EXIF calibration/pairings (0x0BF000+)!
 *   - Always reads back all 761,856 bytes and verifies 100% bit-exact SHA-256!
 */
object Br23UsbFlasher {

    const val JIELI_VID = 0x4C4A
    const val BR23_PID = 0x2342

    const val SAFE_FLASH_START = 0x005000
    const val SAFE_FLASH_LEN = 0x0BA000 // 761,856 bytes (0x005000..0x0BF000)
    const val EXPECTED_CHIP_KEY = 0xF181
    private const val LOADER_ADDR = 0x00012000 // 73728
    private const val LOADER_ARG_SPI_NOR = 0x0001
    private const val UFW_TOTAL_SIZE = 786_848

    private val CRC16_TABLE = IntArray(256).apply {
        for (i in 0 until 256) {
            var c = i shl 8
            repeat(8) {
                c = if ((c and 0x8000) != 0) ((c shl 1) xor 0x1021) and 0xFFFF else (c shl 1) and 0xFFFF
            }
            this[i] = c
        }
    }

    // GB2312 bytes of JieLi's CrcDecode magic string ("孟黎我爱你，玉林")
    private val MENGLI_MAGIC = byteArrayOf(
        0xC3.toByte(), 0xCF.toByte(), 0xC0.toByte(), 0xE8.toByte(),
        0xCE.toByte(), 0xD2.toByte(), 0xB0.toByte(), 0xAE.toByte(),
        0xC4.toByte(), 0xE3.toByte(), 0xA3.toByte(), 0xAC.toByte(),
        0xD3.toByte(), 0xF1.toByte(), 0xC1.toByte(), 0xD6.toByte()
    )

    data class ValidatedFirmware(
        val name: String,
        val formatLabel: String,
        val slice0x5000: ByteArray,
        val sha256Hex: String,
        val details: String
    )

    data class ProbeInfo(
        val vendor: String,
        val product: String,
        val revision: String,
        val chipKey: Int,
        val flashId: Int,
        val devType: Int,
        val usbBufSize: Int
    )

    data class FlashResult(
        val success: Boolean,
        val chipKey: Int,
        val flashId: Int,
        val expectedSha256: String,
        val readbackSha256: String,
        val elapsedMs: Long,
        val summary: String
    )

    // ---- JieLi CRC-16, Ciphers, & Full 7-CRC UFW Validator ----

    fun jlCrc16(data: ByteArray, off: Int = 0, len: Int = data.size - off, init: Int = 0x0000): Int {
        var c = init and 0xFFFF
        for (i in off until off + len) {
            val b = data[i].toInt() and 0xFF
            c = ((c shl 8) and 0xFFFF) xor CRC16_TABLE[((c shr 8) xor b) and 0xFF]
        }
        return c
    }

    fun jlEncCrypt(data: ByteArray, off: Int = 0, len: Int = data.size - off, key: Int = 0xF181): ByteArray {
        val out = ByteArray(len)
        var k = key and 0xFFFF
        for (i in 0 until len) {
            out[i] = ((data[off + i].toInt() and 0xFF) xor (k and 0xFF)).toByte()
            k = if ((k and 0x8000) != 0) ((k shl 1) xor 0x1021) and 0xFFFF else (k shl 1) and 0xFFFF
        }
        return out
    }

    fun jlCrcCipher(data: ByteArray, key: Long = 0xFFFFFFFFL): ByteArray {
        val out = data.copyOf()
        val hi = ByteArray(2).apply {
            this[0] = ((key shr 16) and 0xFF).toByte()
            this[1] = ((key shr 24) and 0xFF).toByte()
        }
        var crc = jlCrc16(hi, 0, 2, (key and 0xFFFF).toInt())
        for (i in out.indices) {
            val m = byteArrayOf(MENGLI_MAGIC[i % MENGLI_MAGIC.size])
            crc = jlCrc16(m, 0, 1, crc)
            out[i] = ((out[i].toInt() and 0xFF) xor (crc and 0xFF)).toByte()
        }
        return out
    }

    fun sfcCrypt(data: ByteArray, baseRel: Int, chipKey: Int = EXPECTED_CHIP_KEY): ByteArray {
        val out = ByteArray(data.size)
        var off = 0
        while (off < data.size) {
            val chunk = minOf(32, data.size - off)
            val rel = baseRel + off
            var k = (chipKey xor (rel ushr 2)) and 0xFFFF
            for (j in 0 until chunk) {
                out[off + j] = ((data[off + j].toInt() and 0xFF) xor (k and 0xFF)).toByte()
                k = if ((k and 0x8000) != 0) ((k shl 1) xor 0x1021) and 0xFFFF else (k shl 1) and 0xFFFF
            }
            off += 32
        }
        return out
    }

    fun sha256Hex(data: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(data)
        return digest.joinToString("") { String.format(Locale.US, "%02X", it.toInt() and 0xFF) }
    }

    /**
     * Validates either a full TD-H8 Gen 4 `.fw` (786,848 B, all 7 UFW CRCs verified!)
     * or a pre-extracted `0x5000..0xBF000` `.bin` flash slice (761,856 B, SFC header CRCs verified!).
     */
    fun parseAndValidateFirmware(raw: ByteArray, displayName: String): ValidatedFirmware {
        return when (raw.size) {
            UFW_TOTAL_SIZE -> {
                val uhdr = jlEncCrypt(raw, 0, 64, EXPECTED_CHIP_KEY)
                val bbH = ByteBuffer.wrap(uhdr).order(ByteOrder.LITTLE_ENDIAN)
                val uCrcHdr = bbH.short.toInt() and 0xFFFF
                val uCrcDir = bbH.short.toInt() and 0xFFFF
                val calcHdr = jlCrc16(uhdr, 2, 62)
                val calcDir = jlCrc16(raw, 0x40, 0x190)
                require(uCrcHdr == calcHdr) { "Invalid UFW header CRC (got 0x${uCrcHdr.toString(16)}, exp 0x${calcHdr.toString(16)})" }
                require(uCrcDir == calcDir) { "Invalid UFW directory CRC (got 0x${uCrcDir.toString(16)}, exp 0x${calcDir.toString(16)})" }

                for (i in 0 until 5) {
                    val ent = jlEncCrypt(raw, 0x40 + i * 80, 80, EXPECTED_CHIP_KEY)
                    val bb = ByteBuffer.wrap(ent).order(ByteOrder.LITTLE_ENDIAN)
                    bb.get(); bb.get(); bb.short // ftype, res, idx
                    val crcFile = bb.short.toInt() and 0xFFFF
                    bb.short // res2
                    val foff = bb.int
                    val flen = bb.int
                    val fname = ent.copyOfRange(64, 80).takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.US_ASCII)
                    val clen = if (fname == "isd_config.ini") (flen + 0x1F) and 0x1F.inv() else flen
                    require(foff >= 0 && foff + clen <= raw.size) { "Corrupt UFW entry $fname bounds" }
                    val calcF = jlCrc16(raw, foff, clen)
                    require(crcFile == calcF) { "UFW CRC mismatch on $fname!" }
                }

                // flash.bin sits at 0x200..0xBF200; extract strictly 0x5000..0xBF000 (761,856 B)
                val slice = raw.copyOfRange(0x200 + SAFE_FLASH_START, 0x200 + SAFE_FLASH_START + SAFE_FLASH_LEN)
                validateSfcAppHeader(slice)
                val sha = sha256Hex(slice)
                ValidatedFirmware(
                    name = displayName,
                    formatLabel = "UFW .fw (All 7 CRCs OK)",
                    slice0x5000 = slice,
                    sha256Hex = sha,
                    details = "Verified all 7 UFW CRCs + SFC app header • Slice 0x5000..0xBF000 (761,856 B)"
                )
            }
            SAFE_FLASH_LEN -> {
                validateSfcAppHeader(raw)
                val sha = sha256Hex(raw)
                ValidatedFirmware(
                    name = displayName,
                    formatLabel = "Raw Flash Slice (SFC CRC OK)",
                    slice0x5000 = raw,
                    sha256Hex = sha,
                    details = "Verified SFC app header CRCs • Slice 0x5000..0xBF000 (761,856 B)"
                )
            }
            else -> throw IllegalArgumentException(
                "Unsupported file size (${raw.size} B). Expected TD-H8 .fw ($UFW_TOTAL_SIZE B) or 0x5000..0xBF000 slice ($SAFE_FLASH_LEN B)."
            )
        }
    }

    private fun validateSfcAppHeader(slice: ByteArray) {
        val hdr256 = sfcCrypt(slice.copyOfRange(0, 256), 0x000, EXPECTED_CHIP_KEY)
        val bb0 = ByteBuffer.wrap(hdr256, 0, 32).order(ByteOrder.LITTLE_ENDIAN)
        val e0HdrCrc = bb0.short.toInt() and 0xFFFF
        require(e0HdrCrc == jlCrc16(hdr256, 2, 30)) { "Invalid SFC area-0 header CRC — not a valid TD-H8 Gen 4 image!" }

        val bb1 = ByteBuffer.wrap(hdr256, 32, 32).order(ByteOrder.LITTLE_ENDIAN)
        val e1HdrCrc = bb1.short.toInt() and 0xFFFF
        require(e1HdrCrc == jlCrc16(hdr256, 34, 30)) { "Invalid SFC app header CRC — not a valid TD-H8 Gen 4 image!" }
    }

    // ---- Android USB Host Device Discovery ----

    fun findJieLiUsbDevice(usbManager: UsbManager): UsbDevice? {
        val devs = usbManager.deviceList.values
        return devs.firstOrNull { it.vendorId == JIELI_VID && it.productId == BR23_PID }
            ?: devs.firstOrNull { it.vendorId == JIELI_VID }
    }

    // ---- Low-Level USB Mass Storage BOT (CBW / Data / CSW) Session ----

    private class BotSession(
        private val conn: UsbDeviceConnection,
        private val intf: UsbInterface,
        private val epOut: UsbEndpoint,
        private val epIn: UsbEndpoint
    ) : AutoCloseable {
        private var tagSeq = 1

        private fun clearHalt(ep: UsbEndpoint) {
            conn.controlTransfer(0x02, 0x01, 0x0000, ep.address, null, 0, 1000)
        }

        private fun bulkWriteAll(buf: ByteArray, timeoutMs: Int = 5000) {
            var off = 0
            while (off < buf.size) {
                val chunk = minOf(16384, buf.size - off)
                val n = conn.bulkTransfer(epOut, buf, off, chunk, timeoutMs)
                if (n < 0) {
                    clearHalt(epOut)
                    throw IllegalStateException("USB Bulk-OUT failed at $off/${buf.size} (rc=$n)")
                }
                off += n
            }
        }

        private fun bulkReadAll(len: Int, timeoutMs: Int = 5000): ByteArray {
            val out = ByteArray(len)
            var off = 0
            while (off < len) {
                val chunk = minOf(16384, len - off)
                val n = conn.bulkTransfer(epIn, out, off, chunk, timeoutMs)
                if (n < 0) {
                    clearHalt(epIn)
                    throw IllegalStateException("USB Bulk-IN failed at $off/$len (rc=$n)")
                }
                if (n == 0) break
                off += n
            }
            return out
        }

        fun executeScsi(cdb: ByteArray, dataOut: ByteArray? = null, dataInLen: Int = 0, timeoutMs: Int = 6000): ByteArray {
            val tag = tagSeq++
            val isIn = dataOut == null && dataInLen > 0
            val xferLen = dataOut?.size ?: dataInLen

            val cbw = ByteArray(31)
            val bb = ByteBuffer.wrap(cbw).order(ByteOrder.LITTLE_ENDIAN)
            bb.putInt(0x43425355) // 'USBC'
            bb.putInt(tag)
            bb.putInt(xferLen)
            cbw[12] = if (isIn) 0x80.toByte() else 0x00.toByte()
            cbw[13] = 0 // LUN 0
            cbw[14] = cdb.size.coerceIn(1, 16).toByte()
            System.arraycopy(cdb, 0, cbw, 15, minOf(16, cdb.size))

            bulkWriteAll(cbw, timeoutMs)

            var received = ByteArray(0)
            if (dataOut != null && dataOut.isNotEmpty()) {
                bulkWriteAll(dataOut, timeoutMs)
            } else if (dataInLen > 0) {
                received = bulkReadAll(dataInLen, timeoutMs)
            }

            val csw = bulkReadAll(13, timeoutMs)
            val cswBb = ByteBuffer.wrap(csw).order(ByteOrder.LITTLE_ENDIAN)
            val sig = cswBb.int
            val rTag = cswBb.int
            cswBb.int // residue
            val status = csw[12].toInt() and 0xFF
            if (sig != 0x53425355 || rTag != tag) {
                throw IllegalStateException("Bad USB CSW signature/tag (sig=0x${sig.toString(16)}, status=$status)")
            }
            if (status != 0) {
                throw IllegalStateException("SCSI command 0x${String.format(Locale.US, "%02X%02X", cdb[0].toInt() and 0xFF, if (cdb.size > 1) cdb[1].toInt() and 0xFF else 0)} failed (CSW status=$status)")
            }
            return received
        }

        fun inquiry(): Triple<String, String, String> {
            val cdb = byteArrayOf(0x12, 0x00, 0x00, 0x00, 36, 0x00)
            val d = executeScsi(cdb, dataInLen = 36)
            val vendor = d.copyOfRange(8, 16).toString(Charsets.US_ASCII).trim()
            val product = d.copyOfRange(16, 32).toString(Charsets.US_ASCII).trim()
            val rev = d.copyOfRange(32, 36).toString(Charsets.US_ASCII).trim()
            return Triple(vendor, product, rev)
        }

        private fun prepareJlCdb(cmd: Int, args: ByteArray): ByteArray {
            val cdb = ByteArray(16) { 0xFF.toByte() }
            cdb[0] = ((cmd shr 8) and 0xFF).toByte()
            cdb[1] = (cmd and 0xFF).toByte()
            System.arraycopy(args, 0, cdb, 2, minOf(14, args.size))
            return cdb
        }

        fun jlCmdExec(cmd: Int, args: ByteArray = ByteArray(0), checkEcho: Boolean = true, timeoutMs: Int = 8000): ByteArray {
            val resp = executeScsi(prepareJlCdb(cmd, args), dataInLen = 16, timeoutMs = timeoutMs)
            val rcmd = ((resp[0].toInt() and 0xFF) shl 8) or (resp[1].toInt() and 0xFF)
            if (checkEcho && rcmd != cmd) {
                throw IllegalStateException("JieLi cmd 0x${cmd.toString(16)} echo mismatch: got 0x${rcmd.toString(16)}")
            }
            return resp.copyOfRange(2, 16)
        }

        fun jlCmdDataIn(cmd: Int, args: ByteArray, len: Int, timeoutMs: Int = 6000): ByteArray =
            executeScsi(prepareJlCdb(cmd, args), dataInLen = len, timeoutMs = timeoutMs)

        fun jlCmdDataOut(cmd: Int, args: ByteArray, data: ByteArray, timeoutMs: Int = 8000) {
            executeScsi(prepareJlCdb(cmd, args), dataOut = data, timeoutMs = timeoutMs)
        }

        // ---- JieLi UBOOT1.00 & LoaderV2 Commands ----

        fun ubootMemWrite(addr: Int, data: ByteArray) {
            val crc = jlCrc16(data)
            val args = ByteArray(9)
            ByteBuffer.wrap(args).order(ByteOrder.BIG_ENDIAN).putInt(addr).putShort(data.size.toShort())
            args[6] = 0x00
            args[7] = (crc and 0xFF).toByte()
            args[8] = ((crc shr 8) and 0xFF).toByte()
            jlCmdDataOut(0xFB06, args, data)
        }

        fun ubootMemJump(addr: Int, arg: Int) {
            val args = ByteBuffer.allocate(6).order(ByteOrder.BIG_ENDIAN).putInt(addr).putShort(arg.toShort()).array()
            jlCmdExec(0xFB08, args)
        }

        fun loaderReadKey(): Int {
            val args = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(0x00AC6900).array()
            val resp = jlCmdExec(0xFC09, args)
            val rev2 = byteArrayOf(resp[5], resp[4])
            val dec = jlCrcCipher(rev2)
            return (dec[0].toInt() and 0xFF) or ((dec[1].toInt() and 0xFF) shl 8)
        }

        fun loaderOnlineDevice(): Pair<Int, Int> {
            val resp = jlCmdExec(0xFC0A)
            val type = resp[0].toInt() and 0xFF
            val id = ByteBuffer.wrap(resp, 2, 4).order(ByteOrder.LITTLE_ENDIAN).int
            return type to id
        }

        fun loaderUsbBufSize(): Int {
            return try {
                val resp = jlCmdExec(0xFC14)
                ByteBuffer.wrap(resp, 0, 4).order(ByteOrder.BIG_ENDIAN).int.coerceIn(256, 4096)
            } catch (_: Exception) {
                512
            }
        }

        fun loaderEraseBlock64k(addr: Int) {
            val args = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(addr).array()
            jlCmdExec(0xFB00, args, timeoutMs = 10000)
        }

        fun loaderEraseSector4k(addr: Int) {
            val args = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(addr).array()
            jlCmdExec(0xFB01, args, timeoutMs = 10000)
        }

        fun loaderWriteFlash(addr: Int, data: ByteArray) {
            val crc = jlCrc16(data)
            val args = ByteArray(9)
            ByteBuffer.wrap(args).order(ByteOrder.BIG_ENDIAN).putInt(addr).putShort(data.size.toShort())
            args[6] = 0x00
            args[7] = (crc and 0xFF).toByte()
            args[8] = ((crc shr 8) and 0xFF).toByte()
            jlCmdDataOut(0xFB04, args, data, timeoutMs = 8000)
        }

        fun loaderReadFlash(addr: Int, len: Int): ByteArray {
            val args = ByteBuffer.allocate(6).order(ByteOrder.BIG_ENDIAN).putInt(addr).putShort(len.toShort()).array()
            return jlCmdDataIn(0xFD05, args, len, timeoutMs = 6000)
        }

        fun loaderResetRunApp() {
            val args = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(1).array()
            try {
                jlCmdExec(0xFC0C, args, checkEcho = false, timeoutMs = 2000)
            } catch (_: Exception) {
                // Device resets immediately and drops USB before CSW
            }
        }

        override fun close() {
            try { conn.releaseInterface(intf) } catch (_: Exception) {}
            try { conn.close() } catch (_: Exception) {}
        }
    }

    private fun openBotSession(usbManager: UsbManager, device: UsbDevice): BotSession {
        var mscIntf: UsbInterface? = null
        var epOut: UsbEndpoint? = null
        var epIn: UsbEndpoint? = null
        for (i in 0 until device.interfaceCount) {
            val intf = device.getInterface(i)
            if (intf.interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE || mscIntf == null) {
                var o: UsbEndpoint? = null
                var n: UsbEndpoint? = null
                for (e in 0 until intf.endpointCount) {
                    val ep = intf.getEndpoint(e)
                    if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                        if (ep.direction == UsbConstants.USB_DIR_OUT) o = ep else n = ep
                    }
                }
                if (o != null && n != null) {
                    mscIntf = intf
                    epOut = o
                    epIn = n
                    if (intf.interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE) break
                }
            }
        }
        require(mscIntf != null && epOut != null && epIn != null) { "No USB Mass Storage Bulk endpoints found on device!" }
        val conn = usbManager.openDevice(device)
            ?: throw IllegalStateException("Cannot open USB device — grant Android USB permission first!")
        if (!conn.claimInterface(mscIntf, true)) {
            conn.close()
            throw IllegalStateException("Failed to claim USB Mass Storage interface (disconnect & reconnect cable)")
        }
        return BotSession(conn, mscIntf, epOut, epIn)
    }

    private fun ensureBr23LoaderRunning(context: Context, bot: BotSession, onStatus: (String) -> Unit): ProbeInfo {
        val (vendor, product, rev) = bot.inquiry()
        onStatus("USB Inquiry: $vendor $product $rev")
        require(vendor.equals("BR23", ignoreCase = true)) {
            "Unexpected chip '$vendor $product' — only JieLi BR23 (TD-H8 Gen 4) is supported!"
        }
        if (product == "UBOOT1.00") {
            onStatus("Installing BR23 flash loader (11 KB -> SRAM 0x12000)...")
            val loaderBlob = context.assets.open("firmware/br23loader.bin").use { it.readBytes() }
            var addr = LOADER_ADDR
            var off = 0
            while (off < loaderBlob.size) {
                val n = minOf(512, loaderBlob.size - off)
                bot.ubootMemWrite(addr, loaderBlob.copyOfRange(off, off + n))
                addr += n
                off += n
            }
            bot.ubootMemJump(LOADER_ADDR, LOADER_ARG_SPI_NOR)
            onStatus("BR23 loader installed & running (SPI0 NOR)")
        }
        val key = bot.loaderReadKey()
        val (devType, flashId) = bot.loaderOnlineDevice()
        val bufSize = bot.loaderUsbBufSize()
        onStatus(String.format(Locale.US, "BR23 Ready • ChipKey=0x%04X • FlashID=0x%06X • Type=0x%02X • IO=%dB", key, flashId, devType, bufSize))
        require(key == EXPECTED_CHIP_KEY) {
            String.format(Locale.US, "Chip key mismatch (got 0x%04X, expected 0x%04X) — aborting for safety!", key, EXPECTED_CHIP_KEY)
        }
        require(devType == 0x03) {
            String.format(Locale.US, "Expected SPI0 NOR (0x03), got 0x%02X — aborting!", devType)
        }
        return ProbeInfo(vendor, product, rev, key, flashId, devType, bufSize)
    }

    /**
     * Connects over USB-C OTG, installs the BR23 RAM loader if needed, and reads chip/flash ID.
     */
    fun probeDevice(context: Context, usbManager: UsbManager, device: UsbDevice, onStatus: (String) -> Unit): ProbeInfo {
        openBotSession(usbManager, device).use { bot ->
            return ensureBr23LoaderRunning(context, bot, onStatus)
        }
    }

    /**
     * Reads the current 0x5000..0xBF000 (761,856 B) flash region cleanly for backup.
     */
    fun backupFlashSlice(
        context: Context,
        usbManager: UsbManager,
        device: UsbDevice,
        onProgress: (Float, String) -> Unit
    ): Pair<ByteArray, String> {
        openBotSession(usbManager, device).use { bot ->
            val info = ensureBr23LoaderRunning(context, bot) { onProgress(0.02f, it) }
            val out = ByteArrayOutputStream(SAFE_FLASH_LEN)
            var addr = SAFE_FLASH_START
            var rem = SAFE_FLASH_LEN
            val ioMax = info.usbBufSize.coerceIn(256, 4096)
            while (rem > 0) {
                val n = minOf(rem, ioMax)
                val chunk = bot.loaderReadFlash(addr, n)
                out.write(chunk)
                addr += n
                rem -= n
                val pct = (SAFE_FLASH_LEN - rem).toFloat() / SAFE_FLASH_LEN
                if ((SAFE_FLASH_LEN - rem) % (ioMax * 8) == 0 || rem == 0) {
                    onProgress(0.05f + pct * 0.95f, String.format(Locale.US, "Backing up flash: %.0f%% (%d / %d KB)", pct * 100f, (SAFE_FLASH_LEN - rem) / 1024, SAFE_FLASH_LEN / 1024))
                }
            }
            val bytes = out.toByteArray()
            val sha = sha256Hex(bytes)
            onProgress(1f, "Backup complete • SHA-256 ${sha.take(12)}...")
            return bytes to sha
        }
    }

    /**
     * Safely flashes ONLY 0x5000..0xBF000 (761,856 B), then reads back every byte and verifies 100% SHA-256!
     */
    fun flashFirmwareVerified(
        context: Context,
        usbManager: UsbManager,
        device: UsbDevice,
        firmware: ValidatedFirmware,
        autoReboot: Boolean,
        onProgress: (Float, String) -> Unit
    ): FlashResult {
        require(firmware.slice0x5000.size == SAFE_FLASH_LEN) { "Invalid flash slice size!" }
        val t0 = System.currentTimeMillis()
        openBotSession(usbManager, device).use { bot ->
            val info = ensureBr23LoaderRunning(context, bot) { onProgress(0.03f, it) }
            val ioMax = info.usbBufSize.coerceIn(256, 4096)

            // 1. Erase strictly 0x005000..0x0BF000 (NEVER below 0x5000 or >= 0xBF000!)
            var addr = SAFE_FLASH_START
            val endAddr = SAFE_FLASH_START + SAFE_FLASH_LEN
            onProgress(0.05f, "Erasing 0x5000..0xBF000 (uboot.boot untouched)...")
            while (addr < endAddr) {
                val step = if ((addr and 0xFFFF) == 0 && (endAddr - addr) >= 0x10000) {
                    bot.loaderEraseBlock64k(addr)
                    0x10000
                } else {
                    bot.loaderEraseSector4k(addr)
                    0x1000
                }
                addr += step
                val frac = (addr - SAFE_FLASH_START).toFloat() / SAFE_FLASH_LEN
                onProgress(0.05f + frac * 0.15f, String.format(Locale.US, "Erasing: %.0f%%", frac * 100f))
            }

            // 2. Write 761,856 bytes
            addr = SAFE_FLASH_START
            var off = 0
            while (off < SAFE_FLASH_LEN) {
                val n = minOf(ioMax, SAFE_FLASH_LEN - off)
                bot.loaderWriteFlash(addr, firmware.slice0x5000.copyOfRange(off, off + n))
                addr += n
                off += n
                if (off % (ioMax * 8) == 0 || off == SAFE_FLASH_LEN) {
                    val frac = off.toFloat() / SAFE_FLASH_LEN
                    onProgress(0.20f + frac * 0.45f, String.format(Locale.US, "Writing: %.0f%% (%d / %d KB)", frac * 100f, off / 1024, SAFE_FLASH_LEN / 1024))
                }
            }

            // 3. Readback ALL 761,856 bytes & verify 100% SHA-256 match!
            val rbOut = ByteArrayOutputStream(SAFE_FLASH_LEN)
            addr = SAFE_FLASH_START
            var rem = SAFE_FLASH_LEN
            while (rem > 0) {
                val n = minOf(ioMax, rem)
                rbOut.write(bot.loaderReadFlash(addr, n))
                addr += n
                rem -= n
                val done = SAFE_FLASH_LEN - rem
                if (done % (ioMax * 8) == 0 || rem == 0) {
                    val frac = done.toFloat() / SAFE_FLASH_LEN
                    onProgress(0.65f + frac * 0.33f, String.format(Locale.US, "Verifying SHA-256 readback: %.0f%%", frac * 100f))
                }
            }

            val rbSha = sha256Hex(rbOut.toByteArray())
            val match = rbSha.equals(firmware.sha256Hex, ignoreCase = true)
            val elapsed = System.currentTimeMillis() - t0
            if (match && autoReboot) {
                onProgress(0.99f, "SHA-256 100% MATCH! Rebooting radio...")
                bot.loaderResetRunApp()
            }
            val msg = if (match) {
                String.format(Locale.US, "FLASH VERIFIED 100%% BIT-EXACT in %.1fs!\nSHA-256: %s", elapsed / 1000f, rbSha)
            } else {
                "SHA-256 MISMATCH! Expected ${firmware.sha256Hex.take(16)} vs got ${rbSha.take(16)} — DO NOT POWER OFF, tap Flash again!"
            }
            onProgress(1f, msg)
            return FlashResult(
                success = match,
                chipKey = info.chipKey,
                flashId = info.flashId,
                expectedSha256 = firmware.sha256Hex,
                readbackSha256 = rbSha,
                elapsedMs = elapsed,
                summary = msg
            )
        }
    }
}
