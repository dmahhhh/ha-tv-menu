# HA TV Menu

🇬🇧 English · 🇩🇪 [Deutsch](README.de.md)

A Home Assistant menu for Android TV and Fire TV – one press on the remote, on top of whatever
is playing.

- **Side menu:** A remote key (e.g. the "butterfly" / App Gallery key on Philips TVs) slides in a
  menu from the left: switch and dim lights, move covers, run scenes/scripts, check sensor values.
- **Doorbell popup:** When someone rings, playback pauses, the door camera's live view (Frigate) appears, and the door can be opened by holding OK (e.g. Nuki). Playback resumes when the
  popup closes.
- **Everything configurable from Home Assistant:** Via MQTT each TV shows up as a device in HA,
  with entities for doorbell, camera, texts, colors, opacity, trigger key and test buttons.
- **Setup from your phone:** Scan the QR code on the TV, enter your credentials, done.
- **Automatic updates** from GitHub Releases (also exposed as an update entity in Home Assistant).

The app speaks English, German, French, Polish and Spanish, following the TV's system language
(on Android 13+ it can also be set per app). The phone setup page follows the phone's language.

> ⚠️ **Disclaimer:** This project – code, translations and documentation – was created entirely by AI
> (Claude by Anthropic), directed and tested by a human. Review it before relying on it, especially
> the door-opening feature. Use at your own risk.

> 🤖 Installing with the help of an AI assistant? Give it [LLM_INSTALL.md](LLM_INSTALL.md).

## Screenshots

| Side menu | Doorbell popup |
|---|---|
| ![Side menu with lights and a cover](docs/screenshots/menu.png) | ![Doorbell popup with camera view and "Open door"](docs/screenshots/doorbell.png) |

| Setup screen on the TV | Setup page on the phone |
|---|---|
| ![Setup screen with five steps and QR code](docs/screenshots/setup.png) | <img src="docs/screenshots/phone.png" width="260" alt="Phone setup page"> |

<sub>Taken on the Android TV emulator. The camera picture is a demo image.</sub>

## Requirements

- Android TV / Google TV with Android 7.1 or newer, or a Fire TV (Fire OS 6/7/8)
- Home Assistant on the same network
- Optional but recommended: an MQTT broker (e.g. the Mosquitto add-on) with the MQTT integration
- Optional for the doorbell popup: [Frigate](https://frigate.video) with the door camera

## Installation

The current APK is always available at:

```
https://github.com/kamilkosek/ha-tv-menu/releases/latest/download/ha-tv-menu.apk
```

**Option A – from a computer via ADB (easiest):**

1. On the TV, enable the developer options and turn on **ADB debugging** (see below for Fire TV).
2. On the computer:
   ```bash
   adb connect <tv-ip>
   adb install ha-tv-menu.apk
   ```
   On first connection the TV asks "Allow debugging?" → **Allow**.

**Option B – directly on the TV:** Install the **Downloader** app (Fire TV) or a file manager with a
browser, enter the address above and install the APK. The downloader app must be allowed to install
unknown apps.

## Setup

When you start **HA TV Menu**, the TV shows five steps and a QR code on the right.

### 1 + 2 · Home Assistant and MQTT

Scan the QR code with your phone and enter:

- **Home Assistant address** – usually found automatically on the network
- **Long-lived access token** – in HA under *Profile → Security → Long-lived access tokens*
- **MQTT** (recommended) – broker address, user, password
- **Doorbell** (optional) – doorbell entity, lock, Frigate URL, camera name
  (suggestions come straight from your Home Assistant)

The QR code's address contains a random key that changes every time the setup screen opens –
without it the page is not reachable. Credentials are stored only on the TV and are never sent
back to the browser.

### 3 · Enable the accessibility service

The app detects keys through an accessibility service. It reads **key presses only**, no screen
content.

**Android TV / Google TV:** Button "Open accessibility settings" →
*Settings → Device Preferences → Accessibility → HA TV Menu* → turn on.

**Fire TV:** Fire OS has no menu entry for third-party services, so once from a computer:

1. *Settings → My Fire TV → Developer options → ADB debugging* → on.
   If the developer options are missing: open *My Fire TV → About* and **click the device name
   7 times**.
2. On the computer:
   ```bash
   adb connect <fire-tv-ip>
   adb shell pm grant l11.hamenu.tv android.permission.WRITE_SECURE_SETTINGS
   ```
3. With the setup screen open, the app turns its service on within a few seconds – and again
   after reboots and updates. Other accessibility services (e.g. Projectivy Launcher) stay active.
4. ADB debugging can be turned off again afterwards.

> Instead of a computer, an Android phone app with ADB support works too (e.g. "Bugjaeger" or
> "Remote ADB Shell"). Fire OS blocks ADB connections from the Fire TV to itself.

### 4 · Learn the trigger key

Choose "Learn key" and press the key you want. On Philips TVs the App Gallery key (keycode 326) is
preset.

- **short press:** the key only opens the menu.
- **long press:** a short press keeps the key's normal function, a long press opens the menu –
  good for Back, Home or media keys.

### 5 · Doorbell (optional)

See [Doorbell popup](#doorbell-popup).

## Choosing the menu content

In Home Assistant, give the entities that should appear in the menu the **label `tv_menu`**
(*Settings → Entities → entity → Labels*). The label name can be changed via MQTT.

| Domain | In the menu |
|---|---|
| `light` | on/off, ◀ ▶ dim in 10 % steps |
| `switch`, `input_boolean`, `fan`, `automation`, `media_player` | on/off |
| `cover` | open/close, ◀ ▶ position in 10 % steps |
| `scene`, `script`, `button`, `input_button` | trigger |
| everything else (sensors …) | shows the state |

Controls: ▲▼ select, OK toggle, ◀ ▶ dim/move, Back or the trigger key closes.

The easiest way is the phone page: **Choose entities & favorites** lists all entities. Tick what this TV
should show, mark favorites with the star, and the app sets the labels in Home Assistant (needs an
administrator's token). With several TVs, choose or create a separate label for each one there.

## More menu features and notifications

Favorites (label `tv_favorite`, adjustable per TV), climate and selection controls, camera previews, the entity editor
and MQTT notifications are described in [docs/menu-extensions.md](docs/menu-extensions.md).

## Doorbell popup

| Setting | Example | Meaning |
|---|---|---|
| Doorbell entity | `binary_sensor.doorbell` | popup appears when it turns `on` |
| Lock entity | `lock.front_door` | "Open door" calls `lock.open` (Nuki: unlatch) |
| Frigate URL | `https://frigate.example.com` | base URL of the Frigate web UI |
| Camera | `front` | camera name in Frigate |
| Popup timeout | `60` s | closes automatically if nobody presses anything |
| Hold to open | `2000` ms | how long OK must be held to open the door |

The live view uses Frigate's MJPEG stream (5 fps, 360 px). Playback is only paused if something is playing, and resumes afterwards. No popup is
shown while the screen is off.

## Settings in Home Assistant (MQTT)

With MQTT set up, each TV appears as a device **"<device name> HA menu"**:

- doorbell popup on/off, doorbell, lock and camera settings
- trigger key (keycode) and short/long mode
- texts, colors (`#RRGGBB`) and opacity of menu and popup
- buttons "Test doorbell popup" and "Open menu"
- sensor "Screen" (on/off)
- **App update** – shows the latest version and installs it on request

Changes apply immediately, no restart needed. Entity names follow the TV's language.

## Updates

The app checks for a new release when the setup screen opens and twice a day. If there is one, the
setup screen shows an update button and the update entity in Home Assistant offers to install it.
Android requires the installation to be confirmed once on the TV. The first time, the system also
asks whether HA TV Menu may install apps (Fire TV: *My Fire TV → Developer options → Apps from
unknown sources*).

## Building

Requires JDK 17+ and the Android SDK (platform 34).

```bash
./gradlew assembleDebug        # unsigned debug APK
./gradlew assembleRelease      # signed, needs keystore.properties
```

`keystore.properties` (not in the repo):

```properties
storeFile=release.jks
storePassword=…
keyAlias=…
keyPassword=…
```

For personal builds, credentials can be baked in from a `.env` file
(`./gradlew assembleRelease -PembedEnv=true`, keys such as `HA_URL`, `HA_TOKEN`, `MQTT_HOST` …).
Never share such APKs. `./push-config.sh <tv-ip>` copies the `.env` to the TV via ADB without
rebuilding (does not work on every Android version – on newer ones the app cannot see files
placed via ADB; use the phone page instead).

**Translations:** All texts live in one table in `tools/translations.py`. After editing, run
`python3 tools/translations.py app/src/main/res` to regenerate the `strings.xml` of every language.
To add a language, add a column and list it in `LANGS`, `SetupServer.LANGUAGES` and
`res/xml/locales_config.xml`.

**Releases:** push a tag `vX.Y.Z` – the GitHub Action builds, signs and publishes the APK.
Required repository secrets: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`.

## License

[MIT](LICENSE)
