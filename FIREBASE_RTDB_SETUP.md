# Nova AI — Firebase Realtime Database & Cloud Functions Setup Guide

## 1. Attached Files Status
- **Found**: `public/assets/aistudio/google-services_82cc3cba.json` (`project_id: novaai-7c27d`)
- **Missing from attachments**:
  1. `novaai-rtdb-import-starter.json` → Generated complete starter seed at **`firebase/novaai-rtdb-import.json`**
  2. `novaai-rtdb-security-rules-starter.json` → Generated hardened production rules at **`database.rules.json`**

## 2. CRITICAL: Android Package Name Mismatch Correction
Your existing Nova AI Android project uses:
- `applicationId`: **`com.aistudio.novaai.k7m4xp`** (`app/build.gradle.kts`)
- `namespace`: **`com.example`**

Your attached `google-services.json` for project **`novaai-7c27d`** was registered with:
- `package_name`: **`com.example.ui.chat`** (and empty `oauth_client: []`)

### Exact Fix Required in Firebase Console (`novaai-7c27d`):
1. Open **Firebase Console → Project `novaai-7c27d` → Project Settings → Your apps → Add app → Android**.
2. Register Android package name **`com.aistudio.novaai.k7m4xp`** (matching `app/build.gradle.kts`).
3. Add your debug and release **SHA-1** and **SHA-256** signing fingerprints (required for Google Sign-In).
4. Enable **Firebase Realtime Database** (`https://novaai-7c27d-default-rtdb.firebaseio.com/`).
5. Download the newly generated `google-services.json` (verify it includes `"package_name": "com.aistudio.novaai.k7m4xp"` and `"firebase_url"`) and replace `app/google-services.json`.

*(Note: Do NOT overwrite `app/google-services.json` with a file containing only `com.example.ui.chat`, or the Gradle `google-services` plugin will fail with `No matching client found for package name 'com.aistudio.novaai.k7m4xp'`.)*

## 3. Enable Firebase Authentication Providers
In **Firebase Console → `novaai-7c27d` → Authentication → Sign-in method**:
1. Enable **Email/Password** (supports Email registration, login, and password reset in `AuthScreen`).
2. Enable **Google** (supports Credential Manager Google Sign-In).

## 4. Import Initial Realtime Database Structure (`/nova`)
1. Open **Firebase Console → `novaai-7c27d` → Realtime Database → Data**.
2. Click the **⋮ menu → Import JSON** and upload **`firebase/novaai-rtdb-import.json`**.
3. Under **`/nova/adminUids`**, remove `REPLACE_WITH_YOUR_FIREBASE_ADMIN_UID` and add your actual Firebase Auth UID with boolean value **`true`**:
   ```json
   "YOUR_FIREBASE_AUTH_UID": true
   ```
   *(Admin UIDs can ONLY be assigned in Firebase Console or via Admin SDK — client writes to `/nova/adminUids` are permanently denied by `database.rules.json`.)*

## 5. Deploy Hardened Realtime Database Security Rules
```bash
firebase use novaai-7c27d
firebase deploy --only database
```

## 6. Deploy Firebase Cloud Functions (Authoritative Quota & Backend Enforcement)
1. Configure Gemini API keys in **Google Cloud Secret Manager** for project `novaai-7c27d` (never place raw provider keys or service account JSON inside the Android APK):
   - `projects/novaai-7c27d/secrets/nova-gemini-key-1`
   - `projects/novaai-7c27d/secrets/nova-gemini-key-2`
2. Build and deploy functions:
   ```bash
   cd backend/functions
   npm install
   npm run build
   firebase deploy --only functions
   ```
3. Set the deployed Functions HTTPS base URL (e.g., `https://us-central1-novaai-7c27d.cloudfunctions.net`) in:
   - RTDB `/nova/appConfig/backendBaseUrl` (applies instantly to all clients in real time!), OR
   - `app/src/main/res/values/strings.xml` → `nova_functions_base_url`.
