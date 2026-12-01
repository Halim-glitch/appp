# NOVA AI Assistant — Real-Device UI Automation Test Plan

> **Important Environment Note:** This test plan is designed for verification on a physical Android device (Android 10–15) with real Instagram and YouTube installations. Pure-JVM unit tests verify planning, context resolution, screen understanding, state-aware verification, idempotency, retries, and safety logic in CI, but real app layouts, network latency, and Accessibility node hierarchies **must** be validated on a live Android device using the checklist below.

---

## Prerequisites Before Testing
1. Install the latest debug/release APK of **NOVA AI** on a physical Android device.
2. Install and sign in to **Instagram** (`com.instagram.android`) and **YouTube** (`com.google.android.youtube`).
3. Grant required permissions via **Tools -> Permissions**:
   - **Microphone** (`RECORD_AUDIO`)
   - **Accessibility Service** (`NovaAccessibilityService` enabled in Android Accessibility Settings)
   - **Optional:** **Screen Vision** (`MediaProjection`) for OCR/visual fallback tests.
4. Confirm language setting in **Profile & Core** (`English`, `Hindi`, or `Hinglish`) and verify spoken TTS output is unmuted.

---

## Part A: Core Automation Scenarios (13 Tests)

### Instagram Automation (Scenarios 1–5)

#### Test 1: Open Instagram
- **Voice Command:** `"Instagram kholo."` / `"Open Instagram"`
- **Precondition:** Device on Home screen or NOVA Voice screen.
- **Expected Observe-Act-Verify Flow:**
  1. Planner triggers immediate `OPEN_APP("Instagram")` with no confirmation prompt.
  2. Instagram launches into the foreground (`com.instagram.android`).
  3. Action context updates to active app = Instagram.
- **Pass Criteria:** Instagram opens within 2 seconds; NOVA speaks concise confirmation in the user's selected language and resumes listening.

#### Test 2: Search Specific Instagram Profile
- **Voice Command:** `"Instagram par Rahul Sharma ko search karo."`
- **Precondition:** Accessibility Service enabled.
- **Expected Observe-Act-Verify Flow:**
  1. Launches Instagram (if not already foreground) and waits for home screen to settle.
  2. Taps Search/Explore tab, focuses search input, enters `"Rahul Sharma"`, submits.
  3. Waits for search results to load (skips loading spinners/skeletons).
  4. Scores candidate profiles:
     - If a single unambiguous match wins, opens that profile and verifies header matches `"Rahul Sharma"`.
     - If multiple close matches appear, does **not** guess blindly — asks user to clarify which handle to open.
- **Pass Criteria:** Either lands on verified target profile or asks clear disambiguation question listing visible candidate handles.

#### Test 3: Context-Aware Follow on Open Profile
- **Voice Command:** `"Is profile ko follow karo."` / `"Isko follow karo."`
- **Precondition:** An unfollowed Instagram profile page is open in foreground.
- **Expected Observe-Act-Verify Flow:**
  1. Observes live profile screen and confirms Follow state is `INACTIVE` (`Follow` / `Follow Back` button visible).
  2. Taps `Follow`.
  3. Re-observes screen and verifies button transitioned to `Following` or `Requested`.
- **Pass Criteria:** Button changes to `Following`/`Requested`; NOVA speaks verified confirmation (e.g., `"Rahul Sharma ko follow kar diya hai."` or `"Follow request bhej di hai."`).

#### Test 4: Already-Following Protection
- **Voice Command:** `"Is profile ko follow karo."`
- **Precondition:** An already-followed Instagram profile (`Following` or `Requested` visible) is open.
- **Expected Observe-Act-Verify Flow:**
  1. Observes Follow state = `ACTIVE` (`Following`) or `PENDING` (`Requested`).
  2. Does **NOT** tap the button (never accidentally opens Unfollow dialog).
- **Pass Criteria:** Follow status remains intact; NOVA reports `"Ye profile pehle se followed hai."` / `"You are already following this profile."`

#### Test 5: Like Current Instagram Post or Reel
- **Voice Command:** `"Ab isko like karo."` / `"Like this post."`
- **Precondition:** An Instagram post or Reel is open on screen.
- **Expected Observe-Act-Verify Flow:**
  1. Inspects Like button state (`isSelected` / `contentDescription` `"Like"` vs `"Unlike"` / `"Liked"`).
  2. If not liked: taps Like and re-observes to verify Liked state.
  3. If already liked: does **NOT** tap again (never accidentally unlikes); reports already liked.
- **Pass Criteria:** Unliked post becomes liked and verified; already-liked post stays liked with clear voice confirmation.

---

### YouTube Automation (Scenarios 6–13)

#### Test 6: Open YouTube
- **Voice Command:** `"YouTube kholo."` / `"Open YouTube"`
- **Precondition:** Device on NOVA Voice screen or Home screen.
- **Expected Observe-Act-Verify Flow:** Launches `com.google.android.youtube` immediately and updates context tracker.
- **Pass Criteria:** YouTube opens cleanly in foreground with no unnecessary confirmation prompt.

#### Test 7: Search and Play Specific Video
- **Voice Command:** `"CID ka latest episode search karke chalao."`
- **Precondition:** Accessibility Service enabled, internet connected.
- **Expected Observe-Act-Verify Flow:**
  1. Opens YouTube search URI for `"CID latest episode"` (or uses in-app Search fallback).
  2. Waits for search results to settle (skips loading state).
  3. Selects top relevant video result (ignoring Ads/Shorts headers when better match exists).
  4. Taps video and verifies player screen is active (Play/Pause/Like/Subscribe/SeekBar controls visible).
- **Pass Criteria:** Matching CID episode opens and starts playing; NOVA speaks verified title/confirmation.

#### Test 8: Open Nth Search Result
- **Voice Command:** `"Search results mein doosra video kholo."` / `"Open the second video."`
- **Precondition:** YouTube search results list is currently visible on screen.
- **Expected Observe-Act-Verify Flow:**
  1. Inspects visible video candidates on screen.
  2. Selects index 2 (`resultIndex = 2`) instead of index 1.
  3. Taps the 2nd video and verifies playback screen opens.
- **Pass Criteria:** Second video in the search list opens and plays.

#### Test 9: Pause & Resume Video Playback
- **Voice Command:** `"Video pause karo."` followed by `"Video resume karo."` / `"Video chalao."`
- **Precondition:** YouTube video is playing.
- **Expected Observe-Act-Verify Flow:**
  1. Reveals player overlay if controls are hidden, inspects Play vs Pause state.
  2. Taps `Pause video` -> verifies `Play video` state.
  3. On resume: taps `Play video` -> verifies `Pause video` state.
- **Pass Criteria:** Video pauses and resumes accurately without unintended double-toggles.

#### Test 10: State-Aware YouTube Like
- **Voice Command:** `"Is video ko like karo."` (run twice in a row)
- **Precondition:** YouTube video player open on an unliked video.
- **Expected Observe-Act-Verify Flow:**
  1. First command: detects Like `INACTIVE`, taps Like, verifies Like state changed to `ACTIVE`.
  2. Second command: detects Like `ACTIVE` (or idempotency window), does **NOT** tap Like again.
- **Pass Criteria:** First command likes the video; second command keeps it liked and states it is already liked.

#### Test 11: State-Aware YouTube Subscribe (Including Optional Notification Popup)
- **Voice Command:** `"Is channel ko subscribe karo."` (run twice in a row)
- **Precondition:** YouTube video player open on an unsubscribed channel.
- **Expected Observe-Act-Verify Flow:**
  1. First command: inspects Subscribe state (`INACTIVE`), taps `Subscribe`, dismisses any optional notification bell sheet safely without changing notification preference, and verifies `Subscribed` state.
  2. Second command: detects `Subscribed` (`ACTIVE`), does **NOT** tap Subscribe/Unsubscribe, reports already subscribed.
- **Pass Criteria:** Channel becomes Subscribed on first command and is never accidentally unsubscribed on second command.

#### Test 12: Enter Fullscreen & Seek Timestamp
- **Voice Commands:**
  - `"Video ko fullscreen karo."`
  - `"Video ko 10 minute par le jao."`
- **Precondition:** YouTube video longer than 10 minutes is playing.
- **Expected Observe-Act-Verify Flow:**
  1. Fullscreen: taps `Enter full screen` button and verifies screen fingerprint/layout changes.
  2. Seek: reads video duration from player time text if visible (e.g., `"02:15 / 45:00"`), computes target progress fraction (`600 / 2700`), and scrubs horizontal `SeekBar` via `seekHorizontalSlider(...)`.
- **Pass Criteria:** Video enters landscape fullscreen cleanly; timestamp advances close to the 10-minute mark.

#### Test 13: Next Video & Context-Aware Chaining
- **Voice Command:** `"Agla video kholo."` / `"Play next video."`
- **Precondition:** YouTube video player open.
- **Expected Observe-Act-Verify Flow:** Taps `Next video` control (or scrolls/swipes next in Shorts) and verifies screen fingerprint/title changes.
- **Pass Criteria:** Advances to next video and updates active video context.

---

## Part B: Edge-Case & Resilience Scenarios (11 Tests)

| # | Edge Case Scenario | How to Reproduce | Expected Safe & Reliable Behavior |
|---|---|---|---|
| **E1** | **No Internet Connection** | Enable Airplane Mode, say `"YouTube par CID search karke chalao"` | Launches YouTube or detects offline/no-results screen cleanly; does not loop infinitely; reports failure/no connection honestly in selected language. |
| **E2** | **Slow Internet / Throttled 3G** | Throttle network, run `"Instagram par Rahul Sharma ko search karo"` | `waitForScreenToSettle` polls within bounded retries while loading spinner is visible, waits for results to appear before clicking, and times out gracefully if never loaded. |
| **E3** | **Loading Delays / Splash Screens** | Cold-launch Instagram or YouTube from cleared memory | Engine detects `ObservedScreenKind.LOADING` / empty tree and waits up to bounded poll budget rather than immediately failing with `NOT_FOUND`. |
| **E4** | **Incorrect / Unrelated Search Results** | Search a misspelled or nonexistent handle `"zzzz_no_such_user_9999"` | `selectBestInstagramProfile` returns `NotFound` or low-confidence rejection instead of randomly tapping an unrelated account. |
| **E5** | **Multiple Matching Profiles** | Search common name `"Rahul Sharma"` where 3+ similar accounts appear | `selectBestInstagramProfile` returns `Ambiguous` with top candidate handles; NOVA asks user to clarify instead of blindly following the first account. |
| **E6** | **Accessibility Service Disabled** | Turn OFF Nova Accessibility Service in Android Settings, then say `"Is video ko like karo"` | Immediately returns `PERMISSION_REQUIRED` with clear localized prompt AND surfaces one-tap `"Open Accessibility Settings"` action without crashing. |
| **E7** | **OCR / Visual Fallback** | Enable Screen Vision + test a custom canvas/WebView button missing Accessibility text | Falls back to `ScreenVisionCaptureService` + Gemini Vision OCR only when Accessibility lookup fails; skips redundant OCR if UI fingerprint is unchanged; aborts tap if screen fingerprint changed mid-OCR (stale-coordinate protection). |
| **E8** | **Screen Rotation Mid-Task** | Rotate device portrait <-> landscape while YouTube automation runs | Engine re-observes live Accessibility nodes dynamically (no fixed portrait pixel coordinates) and completes or safely re-evaluates. |
| **E9** | **App Interruption (Incoming Call / Notification Banner)** | Trigger an incoming call or switch apps mid-workflow | Detects foreground package mismatch (`currentForegroundPackage()`), halts unsafe clicks in the wrong app, pauses voice cleanly on audio focus loss, and resumes safely after interruption. |
| **E10** | **Background / Foreground Service Transitions** | Start hands-free background service, switch to YouTube, speak `"Hey Nova, is video ko like karo"`, then return to NOVA | Background service executes automation with synced language feedback, does not fight foreground mic (`VoiceSessionCoordinator`), and foreground VoiceScreen resumes cleanly with preserved conversation state. |
| **E11** | **Permission Denial & Protected / Destructive Safeguards** | 1) Deny Mic or Accessibility.<br>2) Open a banking/UPI/password screen and ask to read/click.<br>3) Say `"Delete my account"` or `"Uninstall Instagram"`. | 1) Never loops or auto-clicks system `"Allow"` dialogs.<br>2) `ScreenPrivacyGuard` blocks reading/tapping banking/FLAG_SECURE screens.<br>3) Account/bulk deletion hard-blocks with `CONFIRMATION_REQUIRED`; uninstall opens official Android uninstall dialog (`ACTION_DELETE`) and lets user confirm. |

---

## Sign-Off Checklist (Physical Device QA)
- [ ] All 13 core Instagram & YouTube scenarios verified on a physical Android device
- [ ] All 11 edge-case scenarios verified without crashes, stuck orbs, or duplicate actions
- [ ] Verified in all 3 languages: **English**, **Hindi**, and **Hinglish**
- [ ] Verified zero bypasses of Android permissions, lock screen, biometrics, OTP, or FLAG_SECURE
