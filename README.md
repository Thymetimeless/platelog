# PlateLog

Open-source calorie tracker. A phone web app (installable as a PWA) plus a tiny self-hosted server for accounts
and sync. A native Android app is being designed: see [docs/ANDROID.md](docs/ANDROID.md).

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

## Self-hosting with accounts and sync

`server/server.py` (Python standard library + SQLite) serves the built app and a small JSON API with user accounts.

1. Copy `dist/` to `~/platelog` and `server/server.py` to `~/platelog-server/` on your server.
2. Install `server/platelog.service` as a systemd **user** unit (`~/.config/systemd/user/`) and enable it.
   It listens on `127.0.0.1:8795`.
3. Publish it privately, for example `tailscale serve --bg --set-path /platelog/ http://127.0.0.1:8795`
   (the app expects to live under `/platelog/`).
4. Add a user: `echo PASSWORD | python3 ~/platelog-server/server.py adduser NAME --db ~/platelog-server/platelog.db`
   (`passwd` instead of `adduser` changes a password and signs that user out everywhere).
5. Later updates: set `PLATELOG_SSH=user@host` in your environment and run `npm run deploy`.

Security: passwords are stored as salted scrypt hashes; sessions use an HttpOnly, Secure, SameSite=Strict cookie;
writes need an `X-PlateLog` header (CSRF); each user's data is separate. Serve it over HTTPS only.

Sync: the browser's localStorage is the working copy (works offline). Changes queue in `platelog.queue` and are sent in
order. Entries sync one by one; water, weights, favorites, products and settings sync as whole documents (last write
wins). API keys never leave the device.

## AI

**With a PlateLog server (recommended):** put `GEMINI_API_KEY=...` (free key at https://aistudio.google.com/apikey)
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
