# Store on Cloudflare (replaces Supabase for the Store)

The app's Store list, publishing, reviews, profile photos and Google sign-in now run on one free Cloudflare Worker + D1 database.
Files (APK, icon, screenshots) still go to GitHub Releases, as before. The admin chat and push are NOT moved yet (still Supabase).

## 1. Tables (D1)
Cloudflare > Storage & databases > D1 > `wzh-store` > **Console** tab. Paste everything from `worker/store-schema.sql`, tap Execute. (Already ran an older version? Just run the one new table: `CREATE TABLE IF NOT EXISTS signing_keys (uid TEXT PRIMARY KEY, key_b64 TEXT NOT NULL, cert_b64 TEXT NOT NULL, updated_at TEXT);`)

## 2. The Worker
Workers & Pages > Create > Worker. Name it exactly `wzh-store` (the app expects
`https://wzh-store.forworkingprojprojects.workers.dev`). Deploy, then **Edit code**, replace everything with `worker/store-worker.js`, Deploy.

## 3. Connect the database
Worker > Settings > Bindings > Add > **D1 database**. Variable name: `DB`. Database: `wzh-store`. Deploy.

## 4. Variables and secrets (Worker > Settings > Variables and secrets)
| Name | Type | Value |
|---|---|---|
| GOOGLE_CLIENT_ID | Text | the same Web client id as `kGoogleWebClientId` in lib/config.dart |
| JWT_SECRET | Secret | any long random text (40+ characters), keep it private |
| ADMIN_KEY | Secret | your password for the admin page |
| GITHUB_REPO | Text | tycweb/apk-files |
| TELEGRAM_BOT_TOKEN | Secret (optional) | same bot token as in Supabase |
| TELEGRAM_CHAT_ID | Text (optional) | same chat id as in Supabase |

## 5. Check
- `https://wzh-store.forworkingprojprojects.workers.dev/` says "WZH Store Worker is running."
- `.../admin` opens the approve / reject page (type ADMIN_KEY). New apps show under **Pending**.

## Notes
- Approving: Telegram sends "New app to review" with a button that opens /admin. The old Approve / Reject buttons in Telegram only come back
  when the chat moves to the Worker too (a Telegram bot can have only one webhook).
- Apps already in Supabase are not copied. Old Supabase-hosted files still load from Supabase. To bring old apps over, export
  `store_apps`, `store_reviews` and the user list (id + email) from Supabase and ask for the import script. Owners are matched by Google email on their next sign-in (table `legacy_owners`).
- Free limits: Workers 100k requests/day; D1 5M row reads/day, 100k row writes/day, 5 GB.

- Signing-key backup (the release key restored on a new phone) now also lives in the Worker's D1 database (table `signing_keys`), not Supabase.
