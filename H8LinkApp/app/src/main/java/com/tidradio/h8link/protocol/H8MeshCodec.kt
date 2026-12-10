package com.tidradio.h8link.protocol

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * H8-Mesh v1 Compact 32-Byte Hardware FSK Packet Codec (fits 1:1 in BK4819 32B FIFO!)
 *
 * Frame layout (32 bytes exact):
 *   [0..1]   Magic: 'H' (0x48), '8' (0x38)
 *   [2]      Type:  0x01=TEXT, 0x02=GPS_PIN, 0x03=ACK, 0x04=SKETCH_CHUNK (32x24 1-bit), 0x05=BEACON
 *   [3]      Flags: bits[7:4]=fragIdx (0..15), bits[3:2]=fragCount-1 (0..3 -> 1..4; 5 for sketch uses fragIdx 0..4), bits[1:0]=TTL (0..3)
 *   [4..5]   u16 msgId (for ACK matching & multi-hop deduplication)
 *   [6..7]   u16 fromId (numeric node ID 0..65534)
 *   [8..9]   u16 toId (0xFFFF = ALL broadcast, else direct peer ID)
 *   [10..29] 20-byte payload
 *   [30..31] u16 CRC-16/CCITT over bytes[0..29]
 */
object H8MeshCodec {
    const val MAGIC_0: Byte = 0x48 // 'H'
    const val MAGIC_1: Byte = 0x38 // '8'

    const val TYPE_TEXT: Int         = 0x01
    const val TYPE_GPS_PIN: Int      = 0x02
    const val TYPE_ACK: Int          = 0x03
    const val TYPE_SKETCH_CHUNK: Int = 0x04
    const val TYPE_BEACON: Int       = 0x05

    const val ADDR_ALL: Int          = 0xFFFF
    const val SKETCH_W: Int          = 32
    const val SKETCH_H: Int          = 24
    const val SKETCH_BYTES: Int      = (SKETCH_W * SKETCH_H) / 8 // 96 bytes = 5 x 20B FSK chunks!

    data class DecodedMeshFrame(
        val type: Int,
        val fragIdx: Int,
        val fragTotal: Int,
        val ttl: Int,
        val msgId: Int,
        val fromId: Int,
        val toId: Int,
        val payload20: ByteArray,
        val raw32: ByteArray
    ) {
        val fromLabel: String get() = fromId.toString()
        val toLabel: String get() = if (toId == ADDR_ALL) "ALL" else toId.toString()
    }

    fun parseNodeId(idStr: String): Int {
        val clean = idStr.trim().uppercase()
        if (clean.isEmpty() || clean == "ALL" || clean == "CQ") return ADDR_ALL
        clean.toIntOrNull()?.let { return it.coerceIn(1, 65534) }
        // Deterministic 16-bit hash for alphanumeric callsigns (e.g. "K5ABC")
        var h = 0x1234
        for (ch in clean) h = ((h * 33) xor ch.code) and 0xFFFF
        return h.coerceIn(1, 65534)
    }

    fun crc16Ccitt(data: ByteArray, len: Int = data.size): Int {
        var crc = 0xFFFF
        for (i in 0 until len) {
            crc = crc xor ((data[i].toInt() and 0xFF) shl 8)
            repeat(8) {
                crc = if ((crc and 0x8000) != 0) ((crc shl 1) xor 0x1021) and 0xFFFF else (crc shl 1) and 0xFFFF
            }
        }
        return crc
    }

    private fun packFrame(
        type: Int,
        fragIdx: Int,
        fragTotal: Int,
        ttl: Int,
        msgId: Int,
        fromId: Int,
        toId: Int,
        payload: ByteArray
    ): ByteArray {
        val out = ByteArray(32)
        out[0] = MAGIC_0
        out[1] = MAGIC_1
        out[2] = (type and 0xFF).toByte()
        val totalCode = (fragTotal - 1).coerceIn(0, 3)
        val flags = ((fragIdx and 0x0F) shl 4) or ((totalCode and 0x03) shl 2) or (ttl and 0x03)
        out[3] = flags.toByte()
        val bb = ByteBuffer.wrap(out, 4, 6).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort((msgId and 0xFFFF).toShort())
        bb.putShort((fromId and 0xFFFF).toShort())
        bb.putShort((toId and 0xFFFF).toShort())
        System.arraycopy(payload, 0, out, 10, minOf(20, payload.size))
        val crc = crc16Ccitt(out, 30)
        out[30] = (crc and 0xFF).toByte()
        out[31] = ((crc shr 8) and 0xFF).toByte()
        return out
    }

    fun encodeTextFrames(
        msgId: Int,
        fromId: Int,
        toId: Int,
        text: String,
        ttl: Int = 2
    ): List<ByteArray> {
        val utf = text.trim().toByteArray(Charsets.UTF_8).let {
            if (it.size > 80) it.copyOf(80) else it
        }
        val total = ((utf.size + 19) / 20).coerceIn(1, 4)
        return (0 until total).map { idx ->
            val start = idx * 20
            val end = minOf(utf.size, start + 20)
            val chunk = ByteArray(20)
            if (start < end) System.arraycopy(utf, start, chunk, 0, end - start)
            packFrame(TYPE_TEXT, idx, total, ttl, msgId, fromId, toId, chunk)
        }
    }

    fun encodeGpsPinFrame(
        msgId: Int,
        fromId: Int,
        toId: Int,
        lat: Double,
        lon: Double,
        note: String = "",
        ttl: Int = 2
    ): ByteArray {
        val payload = ByteArray(20)
        val bb = ByteBuffer.wrap(payload, 0, 8).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt((lat * 100_000.0).roundToInt())
        bb.putInt((lon * 100_000.0).roundToInt())
        val noteBytes = note.trim().toByteArray(Charsets.UTF_8)
        System.arraycopy(noteBytes, 0, payload, 8, minOf(12, noteBytes.size))
        return packFrame(TYPE_GPS_PIN, 0, 1, ttl, msgId, fromId, toId, payload)
    }

    fun encodeAckFrame(
        ackMsgId: Int,
        fromId: Int,
        toId: Int,
        heardRssiDbm: Int
    ): ByteArray {
        val payload = ByteArray(20)
        val bb = ByteBuffer.wrap(payload, 0, 4).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort((ackMsgId and 0xFFFF).toShort())
        bb.putShort(heardRssiDbm.coerceIn(-140, 0).toShort())
        return packFrame(TYPE_ACK, 0, 1, 0, ackMsgId, fromId, toId, payload)
    }

    fun sketchBitsToBytes(bits: BooleanArray): ByteArray {
        val out = ByteArray(SKETCH_BYTES)
        for (i in 0 until minOf(bits.size, SKETCH_W * SKETCH_H)) {
            if (bits[i]) {
                out[i / 8] = (out[i / 8].toInt() or (1 shl (i % 8))).toByte()
            }
        }
        return out
    }

    fun sketchBytesToBits(bytes: ByteArray): BooleanArray {
        val out = BooleanArray(SKETCH_W * SKETCH_H)
        for (i in out.indices) {
            val bIdx = i / 8
            if (bIdx < bytes.size) {
                out[i] = ((bytes[bIdx].toInt() shr (i % 8)) and 1) != 0
            }
        }
        return out
    }

    fun encodeSketchFrames(
        msgId: Int,
        fromId: Int,
        toId: Int,
        bits: BooleanArray,
        ttl: Int = 1
    ): List<ByteArray> {
        val packed = sketchBitsToBytes(bits) // 96 bytes -> 5 chunks of 20B (last chunk 16B)
        return (0 until 5).map { idx ->
            val chunk = ByteArray(20)
            val start = idx * 20
            val len = minOf(20, packed.size - start)
            if (len > 0) System.arraycopy(packed, start, chunk, 0, len)
            packFrame(TYPE_SKETCH_CHUNK, idx, 4, ttl, msgId, fromId, toId, chunk)
        }
    }

    fun decodeFrame(raw32: ByteArray): DecodedMeshFrame? {
        if (raw32.size < 32) return null
        if (raw32[0] != MAGIC_0 || raw32[1] != MAGIC_1) return null
        val expectedCrc = crc16Ccitt(raw32, 30)
        val rxCrc = (raw32[30].toInt() and 0xFF) or ((raw32[31].toInt() and 0xFF) shl 8)
        if (expectedCrc != rxCrc) return null
        val type = raw32[2].toInt() and 0xFF
        val flags = raw32[3].toInt() and 0xFF
        val fragIdx = (flags shr 4) and 0x0F
        val fragTotal = if (type == TYPE_SKETCH_CHUNK) 5 else (((flags shr 2) and 0x03) + 1)
        val ttl = flags and 0x03
        val bb = ByteBuffer.wrap(raw32, 4, 6).order(ByteOrder.LITTLE_ENDIAN)
        val msgId = bb.short.toInt() and 0xFFFF
        val fromId = bb.short.toInt() and 0xFFFF
        val toId = bb.short.toInt() and 0xFFFF
        val payload20 = raw32.copyOfRange(10, 30)
        return DecodedMeshFrame(type, fragIdx, fragTotal, ttl, msgId, fromId, toId, payload20, raw32.copyOf(32))
    }

    fun parseGpsPayload(payload20: ByteArray): Triple<Double, Double, String> {
        val bb = ByteBuffer.wrap(payload20, 0, 8).order(ByteOrder.LITTLE_ENDIAN)
        val lat = bb.int / 100_000.0
        val lon = bb.int / 100_000.0
        val note = payload20.copyOfRange(8, 20).takeWhile { it != 0.toByte() }.toByteArray().toString(Charsets.UTF_8).trim()
        return Triple(lat, lon, note)
    }

    fun parseAckPayload(payload20: ByteArray): Pair<Int, Int> {
        val bb = ByteBuffer.wrap(payload20, 0, 4).order(ByteOrder.LITTLE_ENDIAN)
        val ackMsgId = bb.short.toInt() and 0xFFFF
        val rssiDbm = bb.short.toInt()
        return ackMsgId to rssiDbm
    }

    fun buildRelayFrame(frame: DecodedMeshFrame): ByteArray? {
        if (frame.ttl <= 0) return null
        return packFrame(
            type = frame.type,
            fragIdx = frame.fragIdx,
            fragTotal = if (frame.type == TYPE_SKETCH_CHUNK) 4 else frame.fragTotal,
            ttl = frame.ttl - 1,
            msgId = frame.msgId,
            fromId = frame.fromId,
            toId = frame.toId,
            payload = frame.payload20
        )
    }
}
