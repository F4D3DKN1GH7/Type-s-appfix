# Type-s-appfix

A small, private replacement controller for **Type S smart RGB fog lamps**
(the ones that show up over Bluetooth as `TYPE_S_LED_FL_01` / `TYPE_S_LED_FL_02`).

It comes in two forms that do the same thing:

- **Android app** (`app/`): install the APK from the
  [latest release](../../releases/latest). It asks only for Bluetooth
  ("Nearby devices"; on Android 8–11, Location, which Android requires for
  Bluetooth scanning). It has no internet permission at all.
- **Web page** (`index.html`): works in Chrome over https, handy for testing.

No account, no analytics, no network calls.

## Android app

### Install

1. On the phone, open the repository's **Releases → latest** and download
   `FogLampController.apk`.
2. Open it. Android will ask you to allow installs from your browser or file
   manager the first time; allow it, then tap **Install**.
3. Force-stop the official Type S app so it doesn't hold the lamps' connection.

### Use

- The first time, press **Connect**. The app listens for a few seconds and takes the
  two fog lamps it hears best. They are recognised by their Bluetooth service ID even
  if they broadcast no name. It remembers them and reconnects whenever the app is open.
- If it took the wrong lamps or found none, open **Setup → Lamp list, password and log**
  to forget lamps, pick them by hand, or show every nearby device.
- **Color**, **Modes** and **Saved** set the look; **Setup** has the vehicle picture,
  background and battery guard. The Prism and Cycle previews are sample colors, because
  the lamps' real patterns are not known yet.
- Scanning runs at full speed only while the app is on screen and a lamp is not
  yet connected. When you leave the app it stops scanning and disconnects:
  nothing runs in the background.
- Every command is checked. If the phone can't send it, or the lamp doesn't answer,
  the app sends it again (up to 5 tries) and reconnects if nothing gets through.
  Leaving the app sends your last change before disconnecting.

### Build

The screen is a page bundled in `app/src/main/assets/ui`, shown in Android's WebView. It has
no internet access. `MainActivity` connects it to the Bluetooth code in `LampManager`.
Fonts: Gruppo and Michroma (SIL Open Font License, texts next to the fonts) and New Academy
by Gustavo Paz L. (CC BY-SA 4.0).

Running the **Build APK** workflow by hand on a branch publishes a `test` pre-release and
leaves `latest` alone.

Every push to `main` builds the APK with GitHub Actions (tests first) and
publishes it as the `latest` release. Locally: `gradle :app:assembleRelease`
with the Android SDK installed.

The signing key in `signing/` is a throwaway key kept in the repo so every build
installs over the previous one. Because the repository is public, anyone could
sign an app with it, so only install builds from this repository's releases.

> Unofficial project, not affiliated with or endorsed by Type S.
> Use at your own risk.

## Features

- On / off
- The lamps' 49-color palette (12 hues × 4 saturation steps) plus white
- Brightness and effect speed
- Modes: Glow, Blink, Strobe, Fade, Prism 1–10, Cycle 1–10
- Several lamp controllers at once (every change goes to all connected lamps)
- Optional lamp password (only needed if one was set in the official app)
- Remembers your last settings in the browser
- Reconnects by itself if a lamp drops out, but only while the page is open and on screen
  (retries back off from 2 s to 30 s and stop when you switch away)
- **Battery protection:** shows the battery voltage and the lamps' low-voltage cut-off,
  and lets you pick the app's Off / Low / Mid / High presets

## Use

Web Bluetooth needs **Chrome on Android** (or desktop Chrome/Edge), and the page
must be served over **https** (or from `localhost`). Opening the file directly
won't let Chrome use Bluetooth.

1. Host `index.html` over https (for example with GitHub Pages: Settings → Pages →
   deploy from the `main` branch, root folder).
2. Turn the lamps on and open the page in Chrome.
3. Tap **Connect lamps**, choose `TYPE_S_LED_FL_01` (or `_02`), and allow Nearby devices.
4. Repeat Connect for a second controller if you have one.

If the lamps don't react, open **Lamp password & log** on the page: the lamps'
replies are shown there.

## What happens without the phone

The app can't reach the lamps once the signal is lost, so any fallback has to come from
the lamps' own hardware. What is known so far:

- The kit is two bulbs plus a separate **Smart Hub** box, which holds the Bluetooth.
  Per Type S, the plain white light works without the hub; the hub adds color and effects
  ([help page](https://help.typesauto.com/hc/en-us/articles/40072918892180-If-I-don-t-connect-the-smart-hub-to-the-battery-will-the-lights-still-work)).
- No known command stores a default look in the hub.
- Another Type S kit (LM57485) uses a Bluetooth module built on a **Nordic nRF51** chip
  ([module manual](https://manualmachine.com/winplus/bleled/11368586-user-manual)). Whether
  the fog light hub uses the same one is not confirmed.
- Nordic chips can take updates over Bluetooth only if the maker built that in. It would show
  up as service `00001530-1212-efde-1523-785feabcd123` or `fe59`. The app logs the
  lamp's services on connect, so the log answers this.

## Protocol notes

Worked out from the official Android app (v3.12.4) for interoperability with
the user's own lamps.

| Item | Value |
| --- | --- |
| Service | `8D96A001-0106-64C2-0001-9ACC4838521C` |
| Write characteristic | `8D96B001-0106-64C2-0001-9ACC4838521C` |
| Notify characteristic | `8D96B002-0106-64C2-0001-9ACC4838521C` |

Each command is 20 bytes:

| Byte | Meaning |
| --- | --- |
| 0 | `0x45` header |
| 1 | sequence number (0–255, increments per command) |
| 2 | command: `0` = light state, `1` = password check |
| 3 | mode: Glow `0x10`, Blink `0x20`, Strobe `0x30`, Fade `0x40`, Prism `0x60+n`, Cycle `0x70+n` (n = 1–10) |
| 4 | brightness (0–100) × 0.7: the app caps fog lamps at 70% |
| 5 | 100 − speed |
| 6 | color index 0–48 (`hue/30 × 4 + saturation step`, 48 = white) |
| 7–18 | zero (for the password command, bytes 3+ hold the ASCII password) |
| 19 | checksum: sum of bytes 1–18, low byte |

"Off" is the header byte followed by zeros.

Command `7` reads the low-voltage protection and command `3` sets it
(bytes 3–10: flags `0x07`, recovery, L level, L wait hi/lo, LL level, LL wait hi/lo).
Voltages are in tenths of a volt, waits in seconds. Fog lamps report and take
values 0.8 V (8) lower than the app shows.

| Preset | Recovery | Off if under… | …for | Or under… | …for |
| --- | --- | --- | --- | --- | --- |
| Off | 12.4 V | (disabled) | | (disabled) | |
| Low | 12.3 V | 11.9 V | 30 min | 11.2 V | 10 s |
| Mid | 12.4 V | 12.0 V | 30 min | 11.3 V | 10 s |
| High | 12.5 V | 12.1 V | 30 min | 11.4 V | 10 s |

The lamps have no shut-off timer of their own; this voltage cut-off is the only
automatic off. The first 16 bytes are then
encrypted with TEA (32 rounds, big-endian words, key `adf78er3haf88ad0`);
the last 4 bytes are sent as-is. Replies on the notify characteristic use the
same encryption.

The page's packet encoder was checked byte-for-byte against the app's own
encryption routine. It has not yet been confirmed on real hardware.
