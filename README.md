# H8 Link — TIDRADIO TD-H8 Gen 4 Digital Companion & Custom Firmware v3.4

**H8 Link** is a native Android companion app (Kotlin / Jetpack Compose) and **Custom Firmware v3.4 Master** for the **TIDRADIO TD-H8 Gen 4** (JieLi AC695N/BR23 + BK4819).

## Highlights

- **H8-Link v3.4 Digital Subsystem (Zero-Dropout BLE Control):**
  - Instant RAM-only VFO tuning (`18–999 MHz`, zero EEPROM wear), live BK4819 RSSI/noise/glitch/AF telemetry, 200-channel bank sync, and live radio settings sync.
  - **Patch H** BT speaker auto-mute fix, **Patch I** Airband/CB AM AGC fix, adjustable BT TX power, thread-safe external flash read/write (`0x09`/`0x0A`), atomic BK4819 FSK transfer (`0x0B`), and 1-packet Signal Hunter (`0x0C`).
- **Native Android USB-C OTG Bootloader Flasher + Cloud Firmware OTA:**
  - Flash TD-H8 Gen 4 firmware directly from your Android phone over USB-C (`VID 0x4C4A / PID 0x2342`) with full UFW CRC validation, strict bootloader (`0x0000–0x4FFF`) & NVRAM (`0xBF000+`) protection, and bit-exact SHA-256 readback verification.
  - **GitHub Auto-Update & Cloud Firmware Catalog:** Check GitHub Releases directly inside **Tools → USB Flasher** to self-update the H8 Link APK and fetch SHA-256 verified `.fw` images from anywhere.
- **Open Digital Ham Radio Suite (`Tools → Ham Suite`):**
  - **Bell 202 1200 bps AFSK + AX.25 / APRS Modem & KISS TCP TNC Server (`:8001`)** — works directly with **APRSdroid** and **WoAD (Winlink)**.
  - **Wireless Hamlib `rigctld` CAT Server (`:4532`)** — Doppler & CAT control for **Gpredict** (ISS tracking), **FLdigi**, **WSJT-X**, and **Ham Radio Deluxe** (RX-only PTT safety lock defaults OFF).
  - **Live SSTV Image Decoder** (`Robot36`, `PD120` ISS `145.800 MHz`, `Martin M1`, `Scottie S1`) + PNG export.
  - **Live CW Morse Goertzel Decoder** with adaptive WPM tracking.
  - **ADIF v3.1.4 (`.adi`) QSO Logbook** with automatic 6-character Maidenhead Grid Square from phone GPS.
- **BK4819 Silicon Modem & H8-Mesh v1:**
  - Hardware DTMF decoder, BK4819 FSK/FFSK sniffer, AF Compander & RX Voice Inversion Descrambler, Smart Signal Hunter, and off-grid **H8-Mesh v1** (CRC-16 text, GPS pins, RSSI ACK, TTL 0–3 relay, and 32×24 finger-sketch canvas).

## Automated Releases (CI/CD)

Pushing a version tag (e.g. `v3.4.0`) triggers [`.github/workflows/release.yml`](.github/workflows/release.yml) to run all DSP & protocol unit tests, compile `H8Link-<tag>.apk`, bundle `firmware/*.fw` + `SHA256SUMS.txt`, and publish a GitHub Release that H8 Link phones automatically detect.

## Documentation

See [TD-H8-Gen4-Custom-Firmware-and-H8Link-Manual.md](TD-H8-Gen4-Custom-Firmware-and-H8Link-Manual.md) for the full firmware architecture, safety boundaries, and operating manual.
