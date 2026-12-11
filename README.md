# SpendWiseAI

SpendWiseAI is a personal-finance Android app for tracking spending and income in Indian rupees, setting budgets, reviewing analytics, and scanning bill images.

## Features

- ₹-branded dashboard with monthly balance, income, expenses, savings, recent activity, and a budget progress card.
- Add and review categorized expenses and income; long-press a transaction to delete it.
- Monthly budget management, spending category breakdowns, and a seven-day spending chart.
- Smart expense capture: full-resolution camera photos, JPG/PNG/HEIC/WebP uploads, on-device ML Kit OCR, and foreground speech recognition. Extracted merchant, date, invoice number, subtotal, GST/tax, payment method and amount can be reviewed and corrected before saving.
- Receipt scans are routed through the existing expense store and Supabase sync; a normalized receipt fingerprint warns before a duplicate is added. Images stay in app cache and are deleted when capture ends; uploads are read in place and are not sent to a server.
- Local-first storage: transactions and the monthly budget remain on-device and available offline.
- Optional Supabase email/password authentication and synchronization. Cloud sync is attempted when online; failed sync leaves local data intact.

## Build

- Android Studio with Android SDK 36 and JDK 17, or Gradle 8.11.1 with the Android SDK installed.
- Run `gradle testDebugUnitTest assembleDebug` (the repository's GitHub Actions workflow runs both).
- The first build downloads the ML Kit text-recognition dependency. OCR runs on-device after installation.

## Supabase setup (optional)

1. Create a Supabase project and enable Email authentication in **Authentication → Providers**. Configure email confirmation to match your desired signup flow.
2. In **Project Settings → API**, copy the project URL and the **publishable** key (legacy name: anon key). These client keys are not service-role secrets. Never use or embed a service-role/secret key in this app or in `local.properties`.
3. Create `local.properties` in the repository root (do not commit it) and set:

   ```properties
   supabase.url=https://YOUR_PROJECT_REF.supabase.co
   supabase.publishableKey=YOUR_SUPABASE_PUBLISHABLE_KEY
   ```

   Alternatively provide `SUPABASE_URL` and `SUPABASE_PUBLISHABLE_KEY` as environment variables to Gradle. The values are compiled into the app; the publishable key is deliberately public, while user access is enforced by Supabase Auth and RLS.
4. Apply [`supabase/schema.sql`](supabase/schema.sql) in the Supabase SQL Editor. It creates or upgrades the user-owned `finance_entries` table with optional receipt metadata and enables per-user row-level policies.
5. Rebuild and install. Sign in/create an account from the profile button. Each account's local cache is stored separately; sign out does not delete local data. Transactions created while signed in are queued locally and synced when online.

## Security and data notes

- The Android app uses only the Supabase publishable/anon key. Never grant client access with a service-role key.
- `finance_entries` has RLS enabled. Policies limit SELECT/INSERT/UPDATE/DELETE to rows whose `user_id` equals `auth.uid()`; the table default binds new records to the authenticated user.
- The SQL migration is part of the repository but must be applied to your own Supabase project. Do not disable RLS or broaden the policies.
- Local app preferences provide offline persistence, not encrypted financial storage. Use Android device security; captured photo files are temporary and deleted when the scanner closes. Uploaded images are read from the selected URI and are not uploaded by this app.
- PDF bill OCR is not implemented; select a supported image format instead. Image uploads are limited to 20 MB.

## Existing functionality

Manual expense entry is retained. From **Add expense**, choose manual entry or the smart scanner; the scanner also offers camera capture, image upload, and voice entry. Camera and microphone permissions are requested only after the user selects the relevant action.
