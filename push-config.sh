#!/usr/bin/env bash
# Überträgt die .env (Zugangsdaten für HA + MQTT) auf den TV und lädt sie neu – ohne Neubau der App.
# Alle übrigen Einstellungen werden in Home Assistant über die MQTT-Entities gepflegt.
# Nutzung: ./push-config.sh [TV-IP]        (oder TV_IP=… bzw. ANDROID_TV_IP=… in der .env)
set -euo pipefail
cd "$(dirname "$0")"
ENV_FILE=.env
TV_IP="${1:-${TV_IP:-$(grep -E '^ANDROID_TV_IP=' "$ENV_FILE" 2>/dev/null | cut -d= -f2- | tr -d '"[:space:]' || true)}}"
if [ -z "$TV_IP" ]; then
  echo "Fehler: TV-IP fehlt. Aufruf: ./push-config.sh <TV-IP>  (oder ANDROID_TV_IP=… in der .env)" >&2
  exit 1
fi
DEV="${TV_IP}:5555"
DIR=/sdcard/Android/data/l11.hamenu.tv/files

adb connect "$DEV" >/dev/null
adb -s "$DEV" shell mkdir -p "$DIR"
adb -s "$DEV" push "$ENV_FILE" "$DIR/config.env" >/dev/null
adb -s "$DEV" logcat -c
adb -s "$DEV" shell am broadcast -a l11.hamenu.tv.RELOAD_CONFIG -p l11.hamenu.tv >/dev/null
sleep 2
adb -s "$DEV" logcat -d -s HAMenu:I | grep -E 'config|setup done|MQTT' || echo "Hinweis: keine Rückmeldung der App (Service aktiv?)"
