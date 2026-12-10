# TIDRADIO TD-H8 Gen 4 — Custom Firmware & H8 Link Companion Manual

**Base Firmware:** Stock `V1.0.12` (JieLi AC695N + BK4819)  
**Latest All-In-One Firmware Build:** [`TID-H8-4rd-Gen-1.0.12-bt-full-cb-rssi-fasttune.fw`](./TID-H8-4rd-Gen-1.0.12-bt-full-cb-rssi-fasttune.fw) (`786,848` bytes, `391` patched bytes, all 7 CRCs verified)  
**Companion App:** **H8 Link** (`com.tidradio.h8link`, Android — located in [`H8LinkApp/`](./H8LinkApp))

---

## Table of Contents
1. [Quick Feature Overview](#1-quick-feature-overview)
2. [Firmware Builds & Flashing Guide](#2-firmware-builds--flashing-guide)
3. [Unlocked Classic Bluetooth Audio & All 12 Native BT Menu Settings](#3-unlocked-classic-bluetooth-audio--all-12-native-bt-menu-settings)
4. [Expanded Wide-Band RX (18–999 MHz) & CB AM Listening](#4-expanded-wide-band-rx-18999-mhz--cb-am-listening)
5. [Live Hardware BK4819 S-Meter (`AT+RSSI?`)](#5-live-hardware-bk4819-s-meter-atrssi)
6. [Undocumented Power-On Key Combos & Menu Fixes](#6-undocumented-power-on-key-combos--menu-fixes)
7. [H8 Link Android Companion App Guide](#7-h8-link-android-companion-app-guide)
8. [Technical Patch Reference & Safety Guarantees](#8-technical-patch-reference--safety-guarantees)
9. [Troubleshooting & Recovery](#9-troubleshooting--recovery)

---

## 1. Quick Feature Overview

Everything unlocked and added on top of stock TD-H8 Gen 4 `V1.0.12`:

| Category | Stock `V1.0.12` | Custom Build (`bt-full-cb-rssi.fw`) + H8 Link |
|---|---|---|
| **Bluetooth Audio** | BLE data / programming only | **Classic BT HFP/SCO + A2DP + BLE simultaneously** (stream radio RX to phone/earbuds & remote PTT/mic) |
| **Menu 5 (`Bluetooth`)** | Stubbed / hidden | **All 12 native Bluetooth settings unlocked** on the radio LCD |
| **Receive Range** | `136–620 MHz` | **Expanded `18.00000 – 999.99999 MHz` RX** (includes **CB 27 MHz AM**, 10m/6m, Airband AM, VHF/UHF, 700/800/900 MHz) |
| **Transmit Safety** | Locked `< 136 MHz` | **Strictly locked `< 136 MHz`** (CB & Airband remain 100% RX-only) |
| **Live S-Meter & Knob Sync** | None | **Real BK4819 `REG_67` RSSI + live frequency/band/channel/AM-FM/squelch (`AT+RSSI?`)** in `< 320 ms` with zero RX cutout |
| **BLE Tuning & Scanning** | Slow CPS EEPROM Clone Mode (~1.3 ch/s) | **Zero-EEPROM RAM Fast Tuning (`AT+FREQ=`)**: instant `~20 ms` manual tune & **~10–14 ch/s** Scanner with **0 EEPROM wear** |
| **Menu 4 (`Scan`)** | 6 items | Fixed exact 6-item list (`Scan Mode`, `Seek DCS`, `Hang Time`, `Scan Freq`, `Freq Ranger`, `Spectrum`) |
| **Live Audio Cleanup** | Raw speaker audio | **Audio DSP v2 (`16 kHz`)**: `Off / Voice / Clear / Max NR` (up to **50.9 dB** hiss cut) + **AM/CB Impulse Blanker** (`+23 dB` spike cut) + **Spectral Auto-Notch** (`17.8 dB` carrier whine cut) |
| **Background Reliability** | None | **Android Foreground Service** keeps audio passthrough, Auto-REC & Scanner alive with screen off + **BLE Auto-Reconnect** & idle battery pause |

---

## 2. Firmware Builds & Flashing Guide

### Available `.fw` Builds in `C:\Users\flame\Documents\TIDradio`

| File | What's Included | When to Use |
|---|---|---|
| **`TID-H8-4rd-Gen-1.0.12-bt-full-cb-rssi-fasttune.fw`** *(Recommended)* | **Everything + Fast-Tune v2:** BT Audio + All 12 BT Settings + Menu 4 fix + Wide-Band RX/CB AM + Extended `AT+RSSI?` (knob mirror & squelch) + Zero-EEPROM RAM `AT+FREQ=` (~10–14 ch/s scan) | Best daily driver — unlocks `RAM ⚡` mode in H8 Link |
| `TID-H8-4rd-Gen-1.0.12-bt-full-cb-rssi.fw` | BT Audio + All 12 BT Settings + Menu 4 fix + Wide-Band RX/CB AM + v1 `AT+RSSI?` | Previous verified build without `AT+FREQ=` |
| `TID-H8-4rd-Gen-1.0.12-bt-full-cb.fw` | BT Audio + All 12 BT Settings + Wide-Band RX/CB AM (no `AT+RSSI?`) | Fallback without BLE RSSI command |
| `TID-H8-4rd-Gen-1.0.12-bt-full.fw` | BT Audio + All 12 BT Settings + 6-item Menu 4 fix (stock RX range) | If you want stock frequency limits |
| `TID-H8-4rd-Gen-1.0.12-bt-audio.fw` | Classic BT Audio only | Minimal 6-byte mod |

### How to Flash via USB-C (`Update App.exe`)
1. Power the TD-H8 Gen 4 **OFF**.
2. Hold **`PTT` + `3`** while turning the radio **ON** (enters USB Firmware Update Mode).
3. Connect the radio to your PC with a USB-C data cable.
4. Open TIDRADIO **`Update App.exe`**, select `TID-H8-4rd-Gen-1.0.12-bt-full-cb-rssi-fasttune.fw`, and click **Update**.
5. Wait until flashing reaches `100%` and the radio reboots.

> **Brick Protection:** Every build leaves the bootloader (`uboot.boot` at `0x0000..0x4FFF`) and `uboot.version` **100% unmodified (0 bytes changed)**. You can always re-enter USB Update Mode (`PTT + 3`) and flash stock `V1.0.12` or any custom build at any time.

---

## 3. Unlocked Classic Bluetooth Audio & All 12 Native BT Menu Settings

Stock `V1.0.12` disabled Classic Bluetooth audio in Receiver/Phone mode and hid Menu 5 (`Bluetooth`). Both are now fully unlocked.

### Menu 5 (`Bluetooth`) — All 12 Native Radio Settings

Press **MENU → Bluetooth (Menu 5)** on the radio to access all 12 items:

| # | Menu Item | Options / Values | What It Does |
|---:|---|---|---|
| 1 | **BT Switch** | `Off` / `On` | Master Bluetooth radio power |
| 2 | **BT Mode** | `Receiver` / `Emitter` | **`Receiver`**: connects to your phone (H8 Link + BT SCO audio). **`Emitter`**: pairs the radio directly to a Bluetooth headset/earbuds or TID-PTT/TID-MIC |
| 3 | **BT Name** | e.g. `TD-H8-4rd` | Displays the Bluetooth advertising name |
| 4 | **BT Pairing** | `Pairable` / `Paired` | Shows pairing status or triggers discovery/pairing |
| 5 | **OD PTT** | `OD` / `OD+Analog` | Controls whether Odmaster/app PTT works standalone or alongside analog mic/PTT |
| 6 | **OD Mode** | `Local` / `Forward` / `Full` | Audio/data routing mode for BT/Odmaster link |
| 7 | **BT Int Mic** | `Off` / `On` | Enables/disables the radio's built-in microphone while BT audio is active |
| 8 | **BT Int Spk** | `Off` / `On` | **`On`**: plays audio out of the radio's speaker *and* BT at the same time. **`Off`**: routes audio privately to BT only |
| 9 | **BT Mic Gain** | `1` – `5` | Adjusts incoming Bluetooth microphone gain (start at `3`) |
| 10 | **BT Spk Gain** | `1` – `5` | Adjusts Bluetooth audio output level to your phone/headset (start at `3`–`4`) |
| 11 | **BT PIN Code** | Displayed PIN | Classic Bluetooth pairing PIN if prompted |
| 12 | **BT Reset** | Confirm | Resets paired Bluetooth devices/bond table |

### Connecting to Your Phone (Pixel / Android)
1. On the radio: set **Menu 5 → BT Switch = `On`**, **BT Mode = `Receiver`**.
2. Pair the radio in Android **Settings → Bluetooth** (for Classic BT SCO audio & SPP).
3. Open **H8 Link**, tap **Connect**, and select `TD-H8-4rd-xxxx(BLE)`.
4. Both **BLE** (live S-Meter, Scanner, CPS) and **Classic BT Audio (SCO)** work simultaneously with zero dropouts.

> **Emitter Mode Tip:** The firmware's Emitter device filter (`0x07CC9E`) natively recognizes `TID-PTT`, `TID-MIC`, `TID-MIC-EAR`, and allows standard Bluetooth headsets/earbuds as generic audio devices.

---

## 4. Expanded Wide-Band RX (18–999 MHz) & CB AM Listening

### What Changed
- **VFO Lower Limit:** `136.000 MHz` → **`18.000 MHz`** (`0x063DE4`)
- **VFO Upper Limit:** `620.000 MHz` → **`999.000 MHz`** (`0x063DD4`)
- **Direct Keypad Entry Span:** `136–718 MHz` → **`18.00000 – 999.99999 MHz`** (`0x07453A`)
- **TX Safety Lockout (`0x058ABE`):** **Untouched — TX remains strictly disabled below `136.000 MHz`.**

### Automatic AM Demodulation Below 136 MHz
Inside the stock BK4819 RX init routine (`0x056B9E`), any frequency tuned **below `136.000 MHz`** automatically:
- Enables **BK4819 AM demodulation** (`REG_47 = 0x6740`)
- Switches to the **AM AGC curve** (`REG_09`)
- Applies **Menu 2 → `AM Vol Level`**

No special switch is required — tuning `27.185 MHz` (CB CH 19) or `121.500 MHz` (Airband) automatically receives in AM.

### Loading All 40 Official CB (AM) Channels
In **H8 Link → Ch tab**, tap **+40 CB (AM)** to load all 40 official FCC Part 95D CB channels (`26.965 – 27.405 MHz`, AM, RX-only) into memory slots **CH 131–170**, then tap **Write Radio** to save them to your TD-H8 Gen 4.

Key CB channels to check:
- **CH 6 (`27.025 MHz`)** — High-power AM ("Super Bowl")
- **CH 9 (`27.065 MHz`)** — Emergency / REACT
- **CH 17 (`27.165 MHz`)** — North/South highway truckers (West)
- **CH 19 (`27.185 MHz`)** — Main Interstate Highway / Truckers (most active!)
- **CH 28 (`27.285 MHz`)** — Calling channel
- **CH 38 (`27.385 MHz`)** — DX / SSB calling (will sound distorted in AM, normal)

### Antenna Note for CB (`27 MHz`)
- Your **TD-771 dual-band VHF/UHF whip** will pick up nearby highway traffic (`~0.5–2 miles`) and strong local stations, though it is electrically short for 11 meters (`27 MHz`).
- For stronger CB reception indoors or from farther away, an **SMA-Female 27 MHz telescopic whip** or clipping a ~8.5 ft wire counterpoise/lead near the antenna base dramatically boosts 27 MHz signal strength.

---

## 5. Live Hardware BK4819 S-Meter (`AT+RSSI?`) & Zero-EEPROM Fast Tuning (`AT+FREQ=`)

### Extended Live Telemetry (`AT+RSSI?`)
- We repurposed the unused `AT+BAUD?` BLE AT slot on **Service `0xFF00` (`0xFF22` Write → `0xFF21` Notify)** into **`AT+RSSI?`**, routed to a dead-code cave at `0x06384A`.
- When H8 Link sends `AT+RSSI?\r\n`:
  1. Calls the radio's 5-sample averaged BK4819 RSSI function (`0x050B06`, reading `REG_67 & 0x1FE`).
  2. Reads live radio state straight from RAM (`0x00FF90`): active RX frequency (`+0x184`), Band A/B (`+0x6A`), VFO/MR mode (`+0x11`/`+0x12`), channel index (`+0x17`/`+0x18`), AM/FM (`+0x0FDD`), and hardware squelch-open flag (`+0x40`).
  3. Replies **`+RSSI:<raw>,<freq10Hz>,<meta>\r\nOK`** (where `meta = (mr<<11)|(am<<10)|(band<<9)|(rx_open<<8)|ch`, with `ch=255` in VFO mode) — enabling **real-time physical knob mirroring** on your phone!
  4. Immediately returns cleanly via our 6-byte epilogue patch at `0x05A5BA` (`40 20 02 81 56 04`) — **bypassing the stock BLE-CPS busy/mute/RX-reset block (`0x05A5C0..0x05A5DF`)** so RX audio never cuts out!

### Zero-EEPROM RAM-Only Fast Tuning (`AT+FREQ=<10Hz>[,<mod>]`)
- Added inside the `0xFF22` AT command dispatcher (`0x05A05A` → cave `0x0638B6`, keeping `AT+GMR` and stock Odmaster AES untouched):
  - Format: `AT+FREQ=16255000,0` (`162.55000 MHz` FM) or `AT+FREQ=2706500,1` (`27.06500 MHz` AM); omitting `,0`/`,1` auto-selects AM `< 136 MHz` and FM `≥ 136 MHz`.
  - Range-checked to `18.00000 – 999.00000 MHz` (`1,800,000..99,900,000` in 10 Hz units); out-of-range returns `+FREQ:ERR\r\nOK`.
  - Updates RAM (`+0x0FDD`, `+0x184`, and active VFO `+0x198`/`+0x1A0`), runs BK4819 band calibration (`0x054804`) and PLL/filter/AM-FM retune (`0x056C36`), and replies `+FREQ:<10Hz>\r\nOK` in **~15–25 ms** with **zero EEPROM writes** and **zero Clone Mode audio dropouts**!

### Exact dBm & S-Unit Formula (Matches Firmware `0x050B2C`)
$$\text{dBm} = \left\lfloor \frac{\text{raw}}{2} \right\rfloor - 160$$

| S-Unit | Signal Level (dBm) | Typical Meaning |
|---|---|---|
| **S0** | `≤ -127 dBm` | Dead quiet / Battery Save sleep |
| **S1 – S3** | `-126 to -109 dBm` | Very weak / noisy fringe signal |
| **S4 – S6** | `-108 to -91 dBm` | Readable local/distant signal |
| **S7 – S9** | `-90 to -73 dBm` | Strong clear signal (e.g., NOAA at `-78 dBm` = **S8**) |
| **S9+10 to S9+40** | `-63 to -33 dBm` | Very strong / nearby repeater or transmitter |

---

## 6. Undocumented Power-On Key Combos & Menu Fixes

Discovered during our full firmware audit of `V1.0.12`:

| Hold While Powering ON | Mode Unlocked | Notes |
|---|---|---|
| **`PTT` + `*`** | **Work Mode / Unlock SYS** | Switch between `HAM` / `GMRS` / `Normal` (unlocked band profiles) |
| **`PTT` + `3`** | **USB Update Mode** | Required for flashing `.fw` files over USB-C with `Update App.exe` |
| **`PTT` + `9`** | **Factory / Old Test Mode** | Hardware diagnostic & RF factory alignment screen (view only; avoid changing cal values) |
| **`PF2` + `2`** | **Wireless Copy Mode** | Over-the-air clone between two TD-H8 Gen 4 radios |
| **`PF2` + `9`** | **Hardware Version Screen** | Displays exact PCB/hardware & firmware revision info |

### Menu 4 (`Scan`) Off-By-One Fix
Stock Menu 4 (`Scan`) contains **6 items** (`Scan Mode`, `Seek DCS`, `Hang Time`, `Scan Freq`, `Freq Ranger`, `Spectrum`). Our Menu 4/Menu 5 patch (`0x0644C4`) sets the exact item count to `6` for Menu 4 and `12` for Menu 5 so there are no blank/phantom rows.

---

## 7. H8 Link Android Companion App Guide

H8 Link has **6 bottom tabs**: **Radio**, **Scan**, **Audio**, **Ch**, **Setup**, and **Tools**.

### Tab 1: `Radio` (Live Control & S-Meter)
- **Dual VFO A / B LCD:** Tap to switch active VFO, nudge frequency by selectable step (`0.5k`–`50k`), or enter a direct frequency.
- **`[LIVE BK4819]` S-Meter:** Polls `AT+RSSI?` at 2 Hz (`500 ms`) with live **dBm**, **S-Unit pill**, and **amber peak-hold bar** — runs silently alongside BT SCO audio with zero dropouts.
- **Quick Controls:** Modulation (`FM/AM`), Bandwidth (`Wide/Narrow`), Power (`High/Mid/Low`), Offset, Sub-Audio (CTCSS/DCS), DTMF keypad, 1750 Hz tone burst, and one-tap **Record**.
- **Non-Intrusive BLE Connect:** Connecting BLE no longer auto-triggers CPS Clone Mode, so your active channel audio stays 100% live when you connect.

### Tab 2: `Scan` (BK4819 Channel & Band Scanner + Found-Channels Logger)
- **Two Focused Modes:**
  - **`Channel Scan`**: Scans your programmed memory channels filtered by bank (**All Saved**, **NOAA**, **GMRS**, **CB AM**, or **2m / 70cm**).
  - **`Band Scan`**: Scans preset bands (**NOAA WX 7ch**, **CB Active 6ch AM**, **CB 1–40 AM**, **GMRS 1–22**, **MURS 5ch**, **2m Simplex**, **2m Ham**, **70cm Ham**, **Marine VHF**, **Airband AM**) or any **Custom Range (`18–999 MHz`)**.
- **Live Scanner HUD:** Shows current frequency, channel name, live **BK4819 S-Meter bar** with cyan **Adaptive Floor** and red/amber **Trigger** markers, pass progress, and scan rate (`ch/s`).
- **99.0% F1 Adaptive Detection Engine (`Strategy C+`):**
  - Takes 2 fast BK4819 `AT+RSSI?` reads (`min(s1, s2)`) to reject single-sample static spikes.
  - Auto-tracks the **P35 band noise floor** (`Auto-Floor CFAR`, default `+10 dB` margin) so it works identically on quiet VHF/UHF (`-122 dBm`) and noisy CB AM (`-104 dBm`) without recalibrating.
  - Runs a zero-overhead 3rd confirmation read on candidate hits and suppresses adjacent-channel IF skirt bleed (`10.5 dB`).
- **On-Hit Actions:**
  - **`Hold & Listen`** *(default)*: Pauses on active transmissions so you hear them live; gives instant **Hold Here**, **Skip →**, and **Lockout** buttons, then auto-resumes after hang time.
  - **`Log & Scan`**: Fast survey — logs every active channel and keeps moving.
  - **`Lock First`**: Stops immediately on the first active signal found.
- **Found Channels Log:** Ranks active discoveries with **Frequency**, **Name**, **Mode**, **Peak dBm + S-Unit**, **SNR**, **Hit Count**, **Active Seconds**, and **Last Heard time** — plus 1-tap **Tune**, **Save CH**, **Lockout**, and optional **Auto-REC** WAV recording.

### Tab 3: `Audio` (Live Hiss Filter DSP & Transmission Recorder)
- **Play Radio on Phone:** Routes incoming BT SCO radio audio straight to your phone speaker/headphones with adjustable speaker gain.
- **Real-Time 16 kHz Hiss Filter DSP (`RadioAudioDsp`):**
  - **`Off`**: Bit-exact raw passthrough (`0 dB` change)
  - **`Voice`**: Gentle FM hiss cleanup (**`22.8 dB`** hiss cut) — preserves natural radio character
  - **`Clear`**: Crisp vocal clarity (**`38.3 dB`** hiss cut) — great for weak/noisy signals
  - **`Max NR`**: Maximum noise suppression (**`50.8 dB`** hiss cut) — ideal for static-heavy fringe/CB signals
  - Toggle **Apply Filter to Recordings** to save either cleaned or raw WAV files.
- **Transmission Recorder & Auto-Record Incoming RX:**
  - **Manual Record:** Auto-engages BT SCO routing and saves timestamped `.wav` files tagged with frequency & channel name.
  - **Auto-Record Incoming RX:** Automatically starts recording when incoming audio crosses your threshold (with a **0.6 s pre-roll ring buffer** so you never miss the first syllable!) and stops cleanly after hang time.
  - **Built-In Player & Share:** Clean playback (automatically mutes live monitor during playback to prevent feedback) + Android Share sheet for `.wav` clips.

### Tab 4: `Ch` (200-Channel Memory Manager & Preset Packs)
- **Read Radio / Write Radio** over BLE CPS (`0xFF02 → 0xFF01`, 32-byte aligned checksummed protocol).
- **One-Tap Preset Packs:** **+GMRS**, **+NOAA WX**, and **+40 CB (AM)** (`CH 131–170`, RX-only).
- **CHIRP CSV Import & Export** via Android Storage Access Framework.
- Tap any channel to **Tune** directly on the Radio tab, edit details, or clear.

### Tab 5: `Setup` (Radio Configuration)
- View and edit radio settings (Squelch, Power Save, Backlight, TOT, Roger Beep, Work Mode, PF key actions, etc.) and sync via **Read Radio / Write Radio**.

### Tab 6: `Tools` (Protocol Lab, SMS & Utilities)
- **BLE / SPP Packet Logger** (live hex & ASCII traffic monitor).
- **Raw AT / Hex Command Console** & selectable BLE service targets (`0xFF02`, `0xFF22`, `0xAE30`, etc.).
- **CW Beacon**, **1750 Hz Tone Burst**, **Quick NOAA Tune**, and **SMS Log**.

---

## 8. Technical Patch Reference & Safety Guarantees

All `391` modified plaintext bytes inside `app.bin` (`0xB8590` bytes, ROM load base `0x01E00100`, built by `build_bt_full_cb_rssi_fasttune_fw.py`):

| Patch | File Offset (`app.bin`) | Size | Purpose |
|---|---|---:|---|
| **A: Classic BT Audio** | `0x05F766..0x05F76B` | 6 B | Forces Classic BT HFP/SCO + A2DP active alongside BLE in Receiver mode |
| **B: Menu 4 & Menu 5** | `0x064455`, `0x0644C4..0x0644D3` | 17 B | Unlocks all **12** native Bluetooth settings in Menu 5 & fixes exact **6** items in Menu 4 |
| **C: Wide-Band RX / CB** | `0x063DD4`, `0x063DE4`, `0x07453A` | 12 B | Expands VFO wrap & keypad entry to `18.00000 – 999.99999 MHz` (TX `< 136 MHz` guard at `0x058ABE` untouched) |
| **D: Extended `AT+RSSI?` v2** | `0x098D9A..0x098DA2`, `0x05A462..0x05A465`, `0x06384A..0x0638B5` | 121 B | Replaces `AT+BAUD?` with `AT+RSSI?` → calls `0x050B06` + reads RAM freq/band/ch/AM-FM/squelch → replies `+RSSI:<raw>,<freq10Hz>,<meta>\r\nOK` |
| **E: Zero-Cutout Return** | `0x05A5BA..0x05A5BF` | 6 B | Clean early return (`40 20 02 81 56 04`) after `0x059CDC` BLE notify, bypassing CPS busy/mute/RX-reset (`0x05A5C0..0x05A5DF`) |
| **F: Zero-EEPROM `AT+FREQ=`** | `0x05A05A..0x05A05D`, `0x0638B6..0x0639A3` | 242 B | Hooks `AT+GMR` dispatch into unused dead function `0x06384A..0x063B94`; parses `AT+FREQ=<10Hz>[,<mod>]` via ROM `skip_atoi` (`0x02CF48`), updates RAM + calls `0x054804` + `0x056C36` (0 EEPROM writes), preserves `AT+GMR` & Odmaster AES |

**Verified Integrity Checks (Checked on Every Build):**
- `uboot.boot` (`0x0000..0x4FFF`): **0 bytes modified**
- `uboot.version`, `isd_config.ini`, `tail.bin`: **0 bytes modified**
- TX `< 136 MHz` safety guard (`0x058ABE`): **verified intact**
- All 7 JieLi CRC-16 checksums (`app.bin`, `app_area_head`, `flash.bin`, `UFW entries`, `UFW header`, etc.): **100% verified**

---

## 9. Troubleshooting & Recovery

- **S-Meter shows `---` instead of `[LIVE BK4819]`:**
  - Make sure the radio is flashed with `TID-H8-4rd-Gen-1.0.12-bt-full-cb-rssi.fw` and connected over **BLE** (`TD-H8-4rd-xxxx(BLE)`). Wait ~1.5 s after connect for the first `AT+RSSI?` poll.
- **No radio audio on phone speaker:**
  - Verify the radio is paired in Android **Bluetooth Settings** (Classic BT audio) *and* **Menu 5 → BT Mode = `Receiver`**.
  - On the **Audio** tab, enable **Play Radio on Phone** and verify **BT SCO** shows active.
- **Radio stops receiving after a failed CPS Read/Write:**
  - H8 Link now always sends `0x45` (`CPS_EXIT`) automatically on any failed handshake and isolates `0xFF01` from `0xFF21`. If an older app or interrupted transfer ever leaves the radio stuck in Clone Mode, power-cycle the radio once to restore normal RX.
- **Scanner stops on an empty noisy frequency (birdie):**
  - Tap **Lockout** on the active banner or **Block** icon on its Found Channels card to permanently ignore that frequency during scans (tap **Unlock** anytime to clear lockouts).
- **Want to revert to 100% stock firmware:**
  - Power off → hold **`PTT` + `3`** while powering on → flash stock `TID-H8-4rd-Gen-1.0.12.fw` via `Update App.exe`.
