# PlateLog for Android: first design

Status: **being built** in the `android/` folder of this repository.

Decisions (2026-12-18):

- Visual direction: **A Ã‚Â· Coral Pop**.
- Widgets: **many sizes** (2x1, 2x2, 4x1, 4x2, 4x4), one resizable widget whose layout follows its size.
- AI: **on the server** (`POST /api/ai`, done in step 2). The app holds no AI key.

## Goals

- A native Android app with the same features as the web app: meal photos (up to 3, with a note, one AI request),
  barcode and GS1 DataMatrix/QR lookup, label reading, describe in words, quick add, favorites and recent foods,
  calorie and macro goals, water, weight, streaks, AI ideas for what is left.
- **Home-screen widgets** that show what is left today and open the camera or the scanner in one tap.
- Same account and data as the web app: it talks to the existing PlateLog server, so the phone, the web app and any
  other device show one diary.
- Fast capture: from the widget to a running AI estimate in two taps.

## Four visual directions

All four have the same screens and features; they differ in look and in what the first screen puts first.
Live mockups: [design/android-mockups.html](design/android-mockups.html) (open it in a browser).

### A Ã‚Â· Coral Pop: continuity with the web app
![Option A](design/option-a-coral-pop.png)

### B Ã‚Â· Midnight Rings: dark, one glance tells the day
![Option B](design/option-b-midnight-rings.png)

### C Ã‚Â· Snap Journal: camera first, the day as a photo feed
![Option C](design/option-c-snap-journal.png)

### D Ã‚Â· Coach: numbers and trends for training goals
![Option D](design/option-d-coach.png)

| | A Coral Pop | B Midnight Rings | C Snap Journal | D Coach |
|---|---|---|---|---|
| First screen shows | kcal ring + macro tiles | 4 rings (kcal, protein, carbs, fat) | photo feed of today | exact numbers + 7-day chart |
| Capture button | floating camera | glowing centre button | wide "Snap a meal" | "Log food" |
| Feels like | friendly, colourful | calm, premium, dark | personal food journal | training tool |
| Best widget | ring + camera/barcode/water | rings | one-tap camera | numbers + chart |
| Light / dark | both (designed light) | dark first | both, follows Material You | both (designed light) |
| Effort | low (styles exist) | medium (ring drawing) | medium (needs photo storage) | medium (charts) |

Mixing is fine, for example D's numbers screen with A's colours, or C's camera widget with any direction.

Direction C keeps meal photos to show them in the feed. Today the photos are only sent to the AI and then dropped;
storing them needs space on the phone and on the server, so C adds that work and a privacy choice.

## Widgets (all directions)

Built with Jetpack Glance, like the Expense Tracker widget. Resizable; the content adapts to the size.

| Size | Shows | Taps |
|---|---|---|
| 2x2 | kcal left (ring, rings or number, per direction) | camera, or opens the app |
| 4x2 | kcal left + protein, carbs, fat + one line (last meal or protein to go) | camera, barcode, +1 glass of water |
| 4x1 (optional) | one line: "724 kcal left Ã‚Â· Protein 52 g to go" | opens the app |

- Updates right after every change in the app, and every 30 minutes otherwise (WorkManager), so it is right after
  midnight too.
- The camera button opens a full-screen capture screen directly, skipping the home screen.
- Widget settings like Expense Tracker's: theme (follow app, light, dark, see-through) and background opacity.

## How it works

Modelled on the Expense Tracker Android app (`android/` in that repository), which already solves login,
background work, widgets and self-updates on this same server setup.

| Part | Choice | Why |
|---|---|---|
| Language and UI | Kotlin, Jetpack Compose, Material 3 | same stack as Expense Tracker |
| Widgets | Jetpack Glance | widgets written like the Compose screens |
| Camera | CameraX | one live preview for meal photos and barcodes |
| Barcodes | ML Kit barcode scanning, bundled model | works offline; reads EAN/UPC, QR and DataMatrix; GS1 parsing ported from `src/gs1.ts` |
| Local data | Room (SQLite) + a send queue | works offline like the web app; same queue rules as `src/sync.ts` |
| Server | the existing PlateLog server and API | one diary for app and web |
| Sign-in | user name and password, session cookie (as Expense Tracker) | the phone never stores the password |
| Background | WorkManager | send the queue, refresh widgets, check for updates |
| Updates | self-update from the server (`/api/app/latest`, signed APK, SHA-256 check) | no app store needed, as in Expense Tracker |

### AI key: move it to the server (recommended)

The web app calls Gemini from the browser, so the key ships inside the app. A native APK can be unpacked, so a key
in the app is readable. Proposal: add `POST /api/analyze` to the PlateLog server; the phone sends the photos and the
note, the server calls Gemini with a key kept in the server's environment, and returns the estimate. The key then
never leaves the server, the web app can use the same endpoint, and the server can enforce a daily limit per user.

### What stays out of the repository

Same rule as Expense Tracker: the repository is public.

- Server address: `serverUrl=` in `~/.gradle/gradle.properties` on the build PC, never in `build.gradle.kts`.
- Signing key and its passwords: a keystore file and `keystore.properties` outside the repo (both gitignored).
- AI keys: only on the server (see above).
- No user data, no database files, no APKs in git.

## Plan

1. Pick a direction (or a mix) and the widget set. **Done: A, many sizes.**
2. Server: `POST /api/ai` (AI on the server). **Done**; the web app uses it too.
3. App skeleton: sign-in, today screen, sync with the send queue, tests for the queue. **Done** (`android/`):
   the local copy is a JSON file (the same shape the server sends), so Room was not needed.
4. Capture: photo flow (up to 3 photos + note, camera or gallery), describe a meal, barcode scanner (Google code scanner + Open Food Facts), manual entry, review screen with editable numbers. **Done** (0.4).
5. Widgets in many sizes (2x1, 2x2, 4x1, 4x2, 4x4), then widget settings. **Done** (0.5): one resizable Glance widget; theme and background in Settings.
6. Rest of the features: favorites, quick add, water, weight, goals, AI ideas. **Done** (0.6): favorites and recent foods, Open Food Facts search, nutrition label photos, editing logged food, weight, AI meal ideas.
7. Signed release, self-update, install on the phone. **Done** (0.3): same updater as the expense tracker app.

Every step is committed and pushed to this repository.

## Open questions for the owner

1. Which direction: A, B, C, D, or a mix (say which parts)?
2. Widgets: are 2x2 and 4x2 enough, or also the 4x1 line?
3. AI on the server (recommended) or keep the key in the app?
4. Direction C only: keep meal photos (phone only, or also on the server)?

## Build the app

Needs JDK 17 and the Android SDK. Put your server address in `~/.gradle/gradle.properties` (not in the repo):

```
platelogServerUrl=https://your-host/platelog/
```

Then, in `android/`: `./gradlew testDebugUnitTest assembleDebug`. The APK is in `app/build/outputs/apk/debug/`.

## Releases and in-app updates

The updater works like the expense tracker app's:

- The app checks `GET /api/app/latest` when it opens and every six hours (WorkManager). A newer release shows an
  "App update available" notification and an "Install update" button in Settings.
- Tapping it asks once for "Install unknown apps", downloads `GET /api/app/download`, checks size and SHA-256, and
  hands the APK to Android's installer. Android only installs an APK signed with the same key as the installed app.
- Publish from `android/`: `.\scripts\publish.ps1 -VersionName 0.4 -Notes "What changed"`. It raises versionCode,
  runs the tests, builds and verifies the signed APK, uploads it to `~/platelog-server/app-releases/` over SSH
  (`PLATELOG_SSH=user@host`) and switches `latest.json` last. Commit the version bump afterwards.
- The release key lives outside the repo; point `PLATELOG_SIGNING` at a properties file with `storeFile`,
  `storePassword`, `keyAlias` and `keyPassword` (publish.ps1 defaults to `~/android-dev/keys/platelog-signing.properties`).
  Keep a backup of it: without the same key, phones cannot update and must reinstall.
