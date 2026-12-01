# Nova AI — Firebase Realtime Database & Cloud Functions Setup Guide

## 1. Active Firebase Configuration (`mera-app-5cbc1`)
- **Project ID**: `mera-app-5cbc1`
- **Android Package Name**: `com.aistudio.novaai.k7m4xp` (matches `app/build.gradle.kts`)
- **Realtime Database URL**: `https://mera-app-5cbc1-default-rtdb.firebaseio.com/`
- **Config Files Updated**:
  - `app/google-services.json` (includes `firebase_url`)
  - `.firebaserc` (`default: "mera-app-5cbc1"`)
  - `app/src/main/res/values/strings.xml` (`nova_rtdb_url`)
  - `database.rules.json` (hardened zero-trust RTDB security rules)
  - `firebase/novaai-rtdb-import.json` (initial `/nova` starter seed)

## 2. Enable Firebase Authentication Providers
In **Firebase Console → `mera-app-5cbc1` → Authentication → Sign-in method**:
1. Enable **Email/Password** (supports Email registration, login, and password reset in `AuthScreen`).
2. Enable **Google** (add your debug/release **SHA-1** and **SHA-256** fingerprints in Project Settings → Your apps → Android, then re-download `google-services.json` once `oauth_client` is populated).

## 3. Import Initial Realtime Database Structure (`/nova`)
1. Open **Firebase Console → `mera-app-5cbc1` → Realtime Database → Data**.
2. Click the **⋮ menu → Import JSON** and upload **`firebase/novaai-rtdb-import.json`**.
3. Under **`/nova/adminUids`**, remove `REPLACE_WITH_YOUR_FIREBASE_ADMIN_UID` and add your actual Firebase Auth UID with boolean value **`true`**.

## 4. Deploy Hardened Realtime Database Security Rules
```bash
firebase use mera-app-5cbc1
firebase deploy --only database
```

## 5. Deploy Firebase Cloud Functions (Authoritative Quota & Backend Enforcement)
1. Configure Gemini API keys in **Google Cloud Secret Manager** for project `mera-app-5cbc1`:
   - `projects/mera-app-5cbc1/secrets/nova-gemini-key-1`
   - `projects/mera-app-5cbc1/secrets/nova-gemini-key-2`
2. Build and deploy functions:
   ```bash
   cd backend/functions
   npm install
   npm run build
   firebase deploy --only functions
   ```
3. Set the deployed Functions HTTPS base URL (e.g., `https://us-central1-mera-app-5cbc1.cloudfunctions.net`) in RTDB `/nova/appConfig/backendBaseUrl` or `strings.xml` → `nova_functions_base_url`.
