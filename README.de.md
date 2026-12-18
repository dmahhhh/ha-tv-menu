# HA TV Menu

🇬🇧 [English](README.md) · 🇩🇪 Deutsch

Ein Home-Assistant-Menü für Android TV und Fire TV – per Tastendruck auf der Fernbedienung,
über jedem laufenden Programm.

- **Seitenmenü:** Eine Taste der Fernbedienung (z. B. die „Schmetterling“-/App-Galerie-Taste
  bei Philips) lässt von links ein Menü hereingleiten. Darin: Lichter schalten und dimmen,
  Rollläden fahren, Szenen/Skripte starten, Sensorwerte ansehen.
- **Klingel-Popup:** Klingelt es an der Tür, pausiert die Wiedergabe, das Live-Bild der
  Türkamera (Frigate) erscheint, und die Tür lässt sich per gedrückt gehaltener OK-Taste
  öffnen (z. B. Nuki). Beim Schließen läuft die Wiedergabe weiter.
- **Alles aus Home Assistant einstellbar:** Über MQTT erscheint jeder Fernseher als Gerät in HA –
  mit Entities für Klingel, Kamera, Texte, Farben, Deckkraft, Auslöser-Taste und Test-Buttons.
- **Einrichtung per Handy:** QR-Code auf dem Fernseher scannen, Zugangsdaten eingeben, fertig.
- **Automatische Updates** aus den GitHub Releases (auch als Update-Entity in Home Assistant).

Die App spricht Deutsch, Englisch, Französisch, Polnisch und Spanisch – passend zur Systemsprache
des Fernsehers (ab Android 13 auch pro App einstellbar). Die Handy-Einrichtungsseite richtet sich
nach der Sprache des Handys.

> ⚠️ **Hinweis:** Dieses Projekt – Code, Übersetzungen und Dokumentation – wurde vollständig von einer KI
> (Claude von Anthropic) erstellt, von einem Menschen angeleitet und getestet. Bitte vor dem Einsatz
> prüfen, besonders die Funktion zum Öffnen der Tür. Nutzung auf eigene Gefahr.

> 🤖 Installierst du die App mit Hilfe eines KI-Assistenten? Gib ihm [LLM_INSTALL.md](LLM_INSTALL.md).

## Screenshots

| Seitenmenü | Klingel-Popup |
|---|---|
| ![Seitenmenü mit Lichtern und Rollladen](docs/screenshots/menu.png) | ![Klingel-Popup mit Kamerabild und „Tür öffnen“](docs/screenshots/doorbell.png) |

| Einrichtung am Fernseher | Einrichtungsseite auf dem Handy |
|---|---|
| ![Einrichtungsbildschirm mit fünf Schritten und QR-Code](docs/screenshots/setup.png) | <img src="docs/screenshots/phone.png" width="260" alt="Einrichtungsseite auf dem Handy"> |

<sub>Aufgenommen im Android-TV-Emulator, hier auf Englisch. Das Kamerabild ist ein Beispielbild.</sub>

## Voraussetzungen

- Android TV / Google TV ab Android 7.1 oder ein Fire TV (Fire OS 6/7/8)
- Home Assistant im selben Netz
- Optional, aber empfohlen: MQTT-Broker (z. B. Mosquitto-Add-on) mit MQTT-Integration in HA
- Optional für das Klingel-Popup: [Frigate](https://frigate.video) mit der Türkamera

## Installation

Die aktuelle APK liegt immer unter dieser Adresse:

```
https://github.com/kamilkosek/ha-tv-menu/releases/latest/download/ha-tv-menu.apk
```

**Variante A – vom PC per ADB (am bequemsten):**

1. Am Fernseher die Entwickleroptionen freischalten und **ADB-Debugging** einschalten
   (siehe unten für Fire TV).
2. Am PC:
   ```bash
   adb connect <IP-des-Fernsehers>
   adb install ha-tv-menu.apk
   ```
   Beim ersten Verbinden erscheint am Fernseher „Debugging zulassen?“ → **Zulassen**.

**Variante B – direkt am Fernseher:** App **Downloader** (Fire TV) bzw. einen Dateimanager
mit Browser installieren, die Adresse oben eingeben und die APK installieren. Dafür muss der
Downloader-App die Installation unbekannter Apps erlaubt werden.

## Einrichtung

Nach dem Start von **HA TV Menu** zeigt der Fernseher fünf Schritte und rechts einen QR-Code.

### 1 + 2 · Home Assistant und MQTT

QR-Code mit dem Handy scannen. Auf der Seite eintragen:

- **Home-Assistant-Adresse** – wird im Netzwerk meist automatisch gefunden
- **Langlebiges Zugriffstoken** – in HA unter *Profil → Sicherheit → Langlebige Zugriffstoken*
- **MQTT** (empfohlen) – Broker-Adresse, Benutzer, Passwort
- **Klingel** (optional) – Klingel-Entity, Schloss, Frigate-URL, Kameraname
  (Vorschläge kommen direkt aus deinem Home Assistant)

Die Adresse des QR-Codes enthält einen zufälligen Schlüssel und ändert sich bei jedem Öffnen –
ohne ihn ist die Seite nicht erreichbar. Zugangsdaten bleiben nur auf dem Fernseher gespeichert
und werden nie wieder an den Browser zurückgeschickt.

### 3 · Bedienungshilfe einschalten

Die App erkennt Tasten über einen Bedienungshilfe-Dienst (Accessibility Service). Er liest
**nur Tastendrücke**, keine Bildschirminhalte.

**Android TV / Google TV:** Button „Bedienungshilfen öffnen“ →
*Einstellungen → Geräteeinstellungen → Bedienungshilfen → HA TV Menu* → einschalten.

**Fire TV:** Fire OS hat für Dienste fremder Apps keinen Menüpunkt. Deshalb einmalig vom PC:

1. *Einstellungen → Mein Fire TV → Entwickleroptionen → ADB-Debugging* einschalten.
   Fehlen die Entwickleroptionen: *Mein Fire TV → Info* öffnen und **7× auf den Gerätenamen**
   klicken.
2. Am PC:
   ```bash
   adb connect <IP-des-Fire-TV>
   adb shell pm grant l11.hamenu.tv android.permission.WRITE_SECURE_SETTINGS
   ```
3. Die App schaltet ihren Dienst innerhalb weniger Sekunden selbst ein (bei geöffnetem
   Einrichtungsbildschirm) – auch nach Neustarts und Updates. Andere Bedienungshilfen
   (z. B. Projectivy Launcher) bleiben dabei aktiv.
4. ADB-Debugging kann danach wieder ausgeschaltet werden.

> Statt eines PCs geht auch eine Android-Handy-App mit ADB-Funktion (z. B. „Bugjaeger“ oder
> „Remote ADB Shell“). Eine Verbindung vom Fire TV zu sich selbst blockiert Fire OS.

### 4 · Auslöser-Taste anlernen

„Taste anlernen“ wählen und die gewünschte Taste drücken. Auf Philips-Fernsehern ist die
App-Galerie-Taste (Keycode 326) schon voreingestellt.

- **kurz drücken:** Die Taste öffnet nur noch das Menü.
- **lang drücken:** Kurz gedrückt behält die Taste ihre normale Funktion, lang gedrückt
  öffnet sie das Menü – gut für Zurück-, Home- oder Medientasten.

### 5 · Klingel (optional)

Siehe [Klingel-Popup](#klingel-popup).

## Menü-Inhalt festlegen

In Home Assistant den Entities, die im Menü erscheinen sollen, das **Label `tv_menu`** geben
(*Einstellungen → Entities → Entity → Labels*). Der Labelname lässt sich per MQTT ändern.

| Domain | Im Menü |
|---|---|
| `light` | an/aus, ◀ ▶ dimmen in 10-%-Schritten |
| `switch`, `input_boolean`, `fan`, `automation`, `media_player` | an/aus |
| `cover` | auf/zu, ◀ ▶ Position in 10-%-Schritten |
| `scene`, `script`, `button`, `input_button` | auslösen |
| alles andere (Sensoren …) | Anzeige des Zustands |

Bedienung: ▲▼ auswählen, OK schalten, ◀ ▶ dimmen/fahren, Zurück oder Auslöser-Taste schließt.

Am einfachsten geht das auf der Handy-Seite: **Entitäten & Favoriten auswählen** zeigt alle Entities.
Anhaken, was dieser Fernseher zeigen soll, Favoriten mit dem Stern markieren – die App setzt die Labels
in Home Assistant (dafür muss das Token einem Administrator gehören). Bei mehreren Fernsehern dort für
jeden ein eigenes Label wählen oder anlegen.

## Weitere Menüfunktionen und Benachrichtigungen

Favoriten (Label `tv_favorite`, pro TV einstellbar), Thermostate und Auswahllisten, Kameravorschau, der Entity-Editor
und MQTT-Benachrichtigungen stehen in [docs/menu-extensions.md](docs/menu-extensions.md) (Englisch).

## Klingel-Popup

| Einstellung | Beispiel | Bedeutung |
|---|---|---|
| Klingel-Entity | `binary_sensor.tuerklingel` | Popup erscheint, wenn sie auf `on` springt |
| Schloss-Entity | `lock.haustuer` | „Tür öffnen“ ruft `lock.open` auf (Nuki: Falle ziehen) |
| Frigate-URL | `https://frigate.example.com` | Basis-URL der Frigate-Oberfläche |
| Kamera | `vorne` | Name der Kamera in Frigate |
| Popup-Timeout | `60` s | schließt automatisch, wenn niemand etwas drückt |
| Halten zum Öffnen | `2000` ms | so lange muss OK gehalten werden, damit die Tür aufgeht |

Das Livebild kommt als MJPEG-Stream aus Frigate (5 Bilder/s, 360 px). Die Wiedergabe wird nur pausiert, wenn gerade etwas läuft,
und nach dem Schließen fortgesetzt. Bei ausgeschaltetem Bildschirm erscheint kein Popup.

## Einstellungen in Home Assistant (MQTT)

Mit eingerichtetem MQTT erscheint jeder Fernseher als Gerät **„<Gerätename> HA-Menü“**:

- Klingel-Popup an/aus, Klingel-, Schloss- und Kamera-Einstellungen
- Auslöser-Taste (Keycode) und Modus kurz/lang
- Texte, Farben (`#RRGGBB`) und Deckkraft von Menü und Popup
- Buttons „Klingel-Popup testen“ und „Menü öffnen“
- Sensor „Bildschirm“ (an/aus)
- **App-Update** – zeigt die neueste Version an und installiert sie auf Knopfdruck

Änderungen wirken sofort, ohne Neustart.

## Updates

Die App prüft beim Öffnen der Einrichtung und zweimal täglich, ob es ein neues Release gibt.
Ist eines da, erscheint auf dem Einrichtungsbildschirm ein Update-Button, und die Update-Entity
in Home Assistant bietet die Installation an. Android verlangt, dass die Installation einmal am
Fernseher bestätigt wird. Beim ersten Mal fragt das System außerdem, ob HA TV Menu Apps
installieren darf (Fire TV: *Mein Fire TV → Entwickleroptionen → Apps unbekannter Herkunft*).

## Selbst bauen

Benötigt JDK 17+ und das Android SDK (Plattform 34).

```bash
./gradlew assembleDebug        # unsignierte Debug-APK
./gradlew assembleRelease      # signiert, braucht keystore.properties
```

`keystore.properties` (nicht im Repo):

```properties
storeFile=release.jks
storePassword=…
keyAlias=…
keyPassword=…
```

Für eigene Builds lassen sich Zugangsdaten aus einer `.env` fest einbauen
(`./gradlew assembleRelease -PembedEnv=true`, Schlüssel wie `HA_URL`, `HA_TOKEN`, `MQTT_HOST` …).
Solche APKs nie weitergeben. Mit `./push-config.sh <TV-IP>` lässt sich die `.env` auch ohne
Neubau per ADB auf den Fernseher übertragen (klappt nicht auf allen Android-Versionen – auf neueren
sieht die App per ADB abgelegte Dateien nicht; dann die Handy-Seite nutzen).

**Übersetzungen:** Alle Texte stehen in einer Tabelle in `tools/translations.py`. Nach Änderungen
`python3 tools/translations.py app/src/main/res` ausführen – das erzeugt die `strings.xml` aller
Sprachen neu. Neue Sprachen: Spalte ergänzen und in `LANGS`, `SetupServer.LANGUAGES` und
`res/xml/locales_config.xml` eintragen.

**Releases:** Ein Tag `vX.Y.Z` pushen – die GitHub Action baut, signiert und veröffentlicht die
APK. Benötigte Repository-Secrets: `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`,
`KEY_PASSWORD`.

## Lizenz

[MIT](LICENSE)
