# Installing HA TV Menu – instructions for AI assistants

This file is written for LLM agents (Claude, ChatGPT, …) that help a user install
**HA TV Menu** on an Android TV / Google TV / Fire TV device. Follow the steps in order.
The app UI is available in English, German, French, Polish and Spanish (follows the TV language);
the phone setup page follows the phone's browser language. Quoted UI labels below are the English ones.

## Facts

| | |
|---|---|
| Package | `l11.hamenu.tv` |
| Accessibility service | `l11.hamenu.tv/l11.hamenu.tv.KeyInterceptService` |
| Latest APK | `https://github.com/kamilkosek/ha-tv-menu/releases/latest/download/ha-tv-menu.apk` |
| Phone setup page | `http://<tv-ip>:8765/s/<random-key>/` – shown as QR code on the TV; key changes on every open |
| Config file on device | `/sdcard/Android/data/l11.hamenu.tv/files/config.env` |
| Log tag | `HAMenu` (`adb logcat -s HAMenu`) |
| Min. Android | 7.1 (API 25) |

## Ask the user first

1. Device type (Android TV / Google TV / Fire TV) and its IP address.
2. Can they use ADB from a computer? (Strongly recommended; on Fire TV it is required once.)
3. Home Assistant URL and a **long-lived access token** (HA → Profile → Security). Do not ask
   them to paste the token into the chat if you can avoid it – they can enter it on the phone
   setup page instead.
4. Optional: MQTT broker host/user/password (recommended – all settings become HA entities).
5. Optional doorbell popup: doorbell entity (switch/binary_sensor/input_boolean that turns `on`),
   lock entity (uses `lock.open`), Frigate base URL, camera name in Frigate.

## Step 1 – Enable ADB on the TV

- **Android TV / Google TV:** Settings → Device Preferences → About → click "Build" 7 times →
  Developer options → USB debugging / Network debugging ON.
- **Fire TV:** Settings → My Fire TV → Developer options → ADB debugging ON. If "Developer
  options" is missing: My Fire TV → About → click the device name 7 times.

## Step 2 – Install

```bash
curl -L -o ha-tv-menu.apk https://github.com/kamilkosek/ha-tv-menu/releases/latest/download/ha-tv-menu.apk
adb connect <tv-ip>:5555        # user must accept "Allow debugging?" on the TV
adb -s <tv-ip>:5555 install -r ha-tv-menu.apk
```

Without a computer: install the **Downloader** app on the TV and enter the APK URL above.

## Step 3 – Enable the accessibility service

The service only reads key events (no screen content).

**Fire TV** (Fire OS shows no UI for third-party accessibility services):

```bash
adb -s <tv-ip>:5555 shell pm grant l11.hamenu.tv android.permission.WRITE_SECURE_SETTINGS
adb -s <tv-ip>:5555 shell am start -n l11.hamenu.tv/.SetupActivity
```

With the setup screen open, the app enables its own service within ~3 s and keeps other enabled
services (e.g. Projectivy Launcher). It also re-enables itself after reboots/updates.
Note: Fire OS blocks ADB connections from the device to itself, so this must come from another
device (PC, or an Android phone app such as "Bugjaeger").

**Android TV / Google TV:** the user enables it in Settings → Device Preferences → Accessibility →
HA TV Menu. The `pm grant` command above works there too and is the non-interactive alternative.

Verify:

```bash
adb -s <tv-ip>:5555 shell settings get secure enabled_accessibility_services   # must contain l11.hamenu.tv
adb -s <tv-ip>:5555 logcat -d -s HAMenu | grep -E 'Service connected|setup done'
```

## Step 4 – Configure

**Preferred:** the user opens the HA TV Menu app on the TV, scans the QR code with the phone and
fills in Home Assistant URL + token, MQTT and doorbell fields. The page suggests entities from HA.

**Alternative via ADB** (no phone): write a config file and reload. Never commit or share it.
This works on older Android versions (e.g. Android 9–11); on newer ones the app may not see files
placed by ADB in its folder (log says `no config file`) – then use the phone page.

```bash
cat > config.env <<'EOF'
HA_URL=http://homeassistant.local:8123
HA_TOKEN=<long-lived-token>
MQTT_HOST=<broker-ip>
MQTT_PORT=1883
MQTT_USER=<user>
MQTT_PASSWORD=<password>
EOF
adb -s <tv-ip>:5555 shell mkdir -p /sdcard/Android/data/l11.hamenu.tv/files
adb -s <tv-ip>:5555 push config.env /sdcard/Android/data/l11.hamenu.tv/files/config.env
adb -s <tv-ip>:5555 shell am broadcast -a l11.hamenu.tv.RELOAD_CONFIG -p l11.hamenu.tv
rm config.env
```

Doorbell keys can be added to the same file: `DOORBELL_ENTITY`, `DOORBELL_LOCK_ENTITY`,
`FRIGATE_URL`, `DOORBELL_CAMERA` (they only act as initial defaults; later changes come from
the setup page or MQTT).

## Step 5 – Trigger key

On the TV setup screen: "Learn key", then press the desired remote key.
Philips TVs default to the App Gallery key (keycode 326). Mode "short press" = short press opens
the menu; "long press" = long press opens it and the key keeps its normal short-press function.
With MQTT, the keycode can also be set via the `number` entity "Trigger key (keycode)".

## Step 6 – Menu content in Home Assistant

Give the entities that should appear in the menu the HA **label `tv_menu`**
(Settings → Entities → select → Labels). Supported: `light` (toggle + dim), `switch`,
`input_boolean`, `fan`, `automation`, `media_player` (toggle), `cover` (open/close/position),
`scene`, `script`, `button`, `input_button` (trigger); everything else is shown read-only.

## Troubleshooting

| Symptom | Check |
|---|---|
| Key does nothing | `enabled_accessibility_services` contains the service? Key learned (setup screen step 4)? `adb shell input keyevent` does **not** reach accessibility services – test with the real remote. |
| "Token missing" / "Not set up" | HA URL/token missing – use the phone setup page. |
| MQTT "Login rejected" | Wrong MQTT user/password. |
| Doorbell popup shows "MJPEG: …" instead of a picture | Camera name does not match Frigate, or Frigate URL not reachable from the TV. |
| Menu empty | No entities carry the label `tv_menu` (or another label is set for this TV; check "Choose entities & favorites" on the phone page). |
| Update fails on Fire TV | Allow "Apps from unknown sources" for HA TV Menu (My Fire TV → Developer options). |

## Safety notes for agents

- Never print or commit the HA token or MQTT password.
- Do not press/hold "Open door" in the doorbell popup during tests – it opens the real door.
  Use the HA button "Test doorbell popup" only after telling the user.
