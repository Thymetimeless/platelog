# Kalculator

Open-source calorie tracker: a phone web app (PWA), a native Android app with home-screen widgets, and a tiny
self-hosted server for accounts and sync. It was first called PlateLog, and folder, service, package and header
names still use `platelog` so existing installs keep working.

It merges the strongest ideas of existing open-source trackers:

| Idea | Borrowed from |
|---|---|
| Snap a meal photo (up to 3), add a note, AI lists each food with grams, kcal and macros; you correct any number | OpenMeal, ai-calorie-tracker, magicmeal |
| Bring your own AI key (Gemini free tier, Claude or OpenAI) | ai-calorie-tracker, Chompass |
| Scan EAN/UPC barcodes and look up nutrition in Open Food Facts | Open Food Facts app, OpenNutriTracker, magicmeal |
| Text search of Open Food Facts | Open Food Facts app |
| Daily calorie and macro goals (Mifflin-St Jeor calculator) | OpenNutriTracker |
| Local-first with JSON export/import | OpenNutriTracker, Chompass |

What is new here:

- **GS1 DataMatrix and GS1 QR codes** are decoded to the product GTIN, so 7-Eleven Thailand ready meals that carry a
  2D code can still be looked up.
- **Nutrition label fallback**: when a barcode is missing from Open Food Facts, photograph the nutrition facts label
  (Thai or English) and the AI reads it. The product is remembered for the next scan.
- **Describe a meal in words** ("chicken rice with soup") when there is nothing to photograph.
- **No meal slots**: one diary per day in the order you ate, for people who do not eat at fixed times.
- Water, weight, favorites, recent foods, streaks and AI ideas for what is left of today's goals.

## Run locally

```bash
npm install
npm run dev      # http://localhost:5173 (local-only mode: no server, data in the browser)
npm run phone    # HTTPS on your LAN for testing the camera on a phone
npm test         # client tests
python server/test_server.py   # server tests
npm run build    # static files in dist/
```

Live barcode scanning needs HTTPS (or localhost). Over plain HTTP the app falls back to a photo of the barcode.

## Set up your own

You need a Linux machine that stays on (the server), a computer to build on, and HTTPS between the phone and the
server. You run your own copy with your own accounts and keys; nothing is shared with anyone else's.

**Server needs:** Python 3 (standard library only), systemd, SSH access, and a way to serve HTTPS. The easy way is
[Tailscale](https://tailscale.com) on both the server and the phone.
**Computer needs:** git and Node.js 22 or newer. For the Android app also JDK 17 and the Android SDK (platform 35).

### 1. Server and web app

On your computer:

```bash
git clone https://github.com/Thymetimeless/kalculator && cd kalculator
npm install && npm run build
ssh user@host "mkdir -p platelog platelog-server .config/systemd/user"
scp -r dist/. user@host:platelog/
scp server/server.py user@host:platelog-server/
scp server/platelog.service user@host:.config/systemd/user/
```

On the server:

```bash
# AI key (free tier at https://aistudio.google.com/apikey); skip if you do not want AI
echo "GEMINI_API_KEY=your-key" > ~/platelog-server/.env && chmod 600 ~/platelog-server/.env
systemctl --user daemon-reload && systemctl --user enable --now platelog
sudo loginctl enable-linger "$USER"      # keep it running after you log out
read -rs PW && echo "$PW" | python3 ~/platelog-server/server.py adduser NAME --db ~/platelog-server/platelog.db
tailscale serve --bg --set-path /platelog/ http://127.0.0.1:8795
```

The server listens on `127.0.0.1:8795` only and the app must live under the `/platelog/` path. Open
`https://your-host/platelog/` and sign in. `passwd` instead of `adduser` changes a password and signs that user out
everywhere. Later updates: set `PLATELOG_SSH=user@host` and run `npm run deploy`.

Without Tailscale, put any HTTPS reverse proxy in front of port 8795 under `/platelog/`. Do not expose it over plain
HTTP, and think twice before putting it on the public internet.

### 2. Android app

There is no ready-made download: the server address is compiled into the app, and updates are signed with your key.

1. Add your address to `~/.gradle/gradle.properties` (never commit it):
   `platelogServerUrl=https://your-host/platelog/`
2. Set `JAVA_HOME` (JDK 17) and `ANDROID_HOME` (the SDK).
3. Try it: `cd android && ./gradlew assembleDebug`, then install `app/build/outputs/apk/debug/app-debug.apk`.
4. For real use with in-app updates, make a signing key once and keep a backup of it:

   ```bash
   keytool -genkeypair -keystore release.jks -alias platelog -keyalg RSA -keysize 4096 -validity 10000
   ```

   Write a properties file next to it with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`, keep both
   outside the repository, and set `PLATELOG_SIGNING` to that file. `./gradlew assembleRelease` builds the APK.
5. Publishing updates to your server (Windows PowerShell; expects the JDK and SDK in `~/android-dev/jdk17` and
   `~/android-dev/sdk`, or pass `-ToolsDir` and `-SigningProps`):
   `.\scripts\publish.ps1 -VersionName 1.0 -Notes "First release"`.

A debug build and a release build use different keys, so uninstall one before installing the other.

### 3. Optional: Open Food Facts

To add missing products, each user makes a free account at https://world.openfoodfacts.org and enters it in the app.
If you publish your own fork, change the app name and contact URL sent to Open Food Facts in
`android/app/src/main/java/app/platelog/data/OffClient.kt`.

Security: passwords are stored as salted scrypt hashes; sessions use an HttpOnly, Secure, SameSite=Strict cookie;
writes need an `X-PlateLog` header (CSRF); each user's data is separate. Serve it over HTTPS only.

Sync: the browser's localStorage is the working copy (works offline). Changes queue in `platelog.queue` and are sent in
order. Entries sync one by one; water, weights, favorites, products and settings sync as whole documents (last write
wins). API keys never leave the device.

## AI

**With a Kalculator server (recommended):** put `GEMINI_API_KEY=...` (free key at https://aistudio.google.com/apikey)
in `~/platelog-server/.env` (`chmod 600`; the systemd unit reads it). Signed-in users then get photo and label reading
through `POST /api/ai`; the key never reaches a phone or browser. Optional: `GEMINI_MODEL` (default
`gemini-3.5-flash-lite`) and `AI_DAILY_LIMIT` per user (default 300).

**Without a server, or to use your own key:** open **Settings** and paste a key for one provider:

- Gemini: https://aistudio.google.com/apikey (free tier has daily limits)
- Claude: https://console.anthropic.com/settings/keys (paid)
- OpenAI: https://platform.openai.com/api-keys (paid)

A key typed in Settings is kept in that browser and sent only to that provider; it is used instead of the server.

## Accuracy

Photo estimates are rough (often 20–40% off, mostly from hidden oil and portion size). Check the numbers on the
review screen. Barcode data comes from Open Food Facts volunteers and can contain mistakes; use
"Re-read from the label" to replace it with the numbers on the pack.

## Licences

Code: MIT (see `LICENSE`). Product data © Open Food Facts contributors, Open Database License; images CC BY-SA.
