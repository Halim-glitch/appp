# Nova AI — Device Control & Screen Automation Tools Reference

This document catalogs the 31 function-calling tools exposed by `NovaDeviceTools` (`DeviceToolBridge.kt`) and executed by `DeviceControlToolExecutor.kt`.

## Canonical Execution Statuses (`ToolExecutionStatus`)

Every tool returns one of the following structured status values:

- `executed` — The action completed and passed post-action verification where applicable.
- `confirmation_required` — A sensitive action was paused until the user explicitly confirms.
- `permission_required` — A required Android runtime permission, Accessibility Service, or MediaProjection authorization is missing.
- `unsupported` — The operation is blocked by Android OS security rules (e.g., programmatic PIN/biometric unlock, direct Wi-Fi/Airplane Mode toggle on Android 10+, or protected sensitive screens).
- `unavailable` — The target app, hardware capability (e.g., flashlight), or system service is not present on this device.
- `invalid_argument` — One or more required arguments were blank, out of range, or malformed.
- `not_found` — No matching contact, photo, app, or UI node was found.
- `ambiguous_target` — Multiple matching contacts or UI targets exist; disambiguation is required before acting.
- `failed` — Execution was attempted but failed or could not be verified.
- `cancelled` — Execution was cancelled or deduplicated by the idempotency guard.

## Tool Catalog (31 Tools)

### Screen Vision & Accessibility Automation
1. `capture_screen` — Captures current UI hierarchy summary and, when Screen Vision is active, a compressed frame. Automatically paused on banking, UPI, wallet, payment, password manager, and lockscreen packages (`ScreenPrivacyGuard`) and handles `FLAG_SECURE` screens cleanly.
2. `click_text` — Clicks a visible UI element in the active foreground app. Prefers exact matches over partial matches, excludes password fields, rejects ambiguous multi-match targets (unless `occurrence_index` is specified), requires `confirmed_sensitive=true` for sensitive buttons (Send, Pay, Buy, Delete, Subscribe, Sign out), and permanently blocks Android permission grant buttons.
3. `input_text` — Types text into the focused or targeted editable field (blocked on sensitive packages; never auto-taps Send/Post buttons).
4. `scroll_screen` — Scrolls the active container (`up`, `down`, `left`, `right`) using node actions with gesture fallback.
5. `go_back` — Triggers Accessibility global Back navigation.
6. `go_home` — Triggers Accessibility global Home navigation.
7. `open_notifications` — Opens the Android notification shade via Accessibility global action.
8. `open_quick_settings` — Opens Android Quick Settings via Accessibility global action.
9. `take_screenshot` — Takes a device screenshot via Accessibility global action (Android 9+).

### Contacts, Gallery & App Automation
10. `search_contact` — Searches device contacts safely (minimum 2 characters, capped at 5 matches, never dumps the full address book).
11. `search_photos` — Queries recent MediaStore images with minimal non-sensitive metadata (`content://` URIs only).
12. `share_photo` — Shares a validated `content://` image URI via Android share sheet or WhatsApp (`confirmed` defaults to `false`; requires explicit confirmation and deduplicated via `ActionIdempotencyGuard`).
13. `automate_whatsapp_message` — Resolves recipient uniquely, drafts the message in WhatsApp, and verifies foreground state. Defaults to `auto_send=false` and `confirmed=false`; sending requires explicit user confirmation.
14. `send_whatsapp_message` — Opens WhatsApp compose screen with a prefilled message (`confirmed` defaults to `false`).
15. `automate_youtube` — Opens YouTube search/playback, verifies YouTube foreground and playback state, and gates Subscribe behind `subscribe_confirmed=true`.
16. `make_phone_call` — Resolves contact uniquely, confirms recipient & number (`confirmed` defaults to `false`), uses `ACTION_CALL` when `CALL_PHONE` is granted (or falls back to `ACTION_DIAL`), and manages speakerphone with modern API 31+ `AudioManager.setCommunicationDevice` plus automatic audio-mode cleanup.

### Device Controls & System Status
17. `lock_screen` — Locks the device screen via Accessibility Service (Android 9+).
18. `wake_screen` — Wakes the display. If the device is PIN/pattern/password/biometric locked, reports honestly that the user must unlock manually.
19. `toggle_flashlight` — Controls the rear camera torch (`on` / `off`).
20. `set_brightness` — Sets screen brightness (`0–100%`, requires `WRITE_SETTINGS`) and verifies the updated brightness value.
21. `get_brightness` — Reads current screen brightness percentage.
22. `adjust_volume` — Adjusts `media`, `ring`, `alarm`, or `notification` stream volume (`up`, `down`, `mute`, `unmute`, or exact percent).
23. `toggle_wifi` — Opens the Android Wi-Fi Internet panel/settings on Android 10+ (direct programmatic toggle is restricted by Android OS).
24. `toggle_bluetooth` — Checks Bluetooth runtime permissions (`BLUETOOTH_CONNECT` on Android 12+) and opens Bluetooth settings where required.
25. `toggle_airplane_mode` — Opens Wireless/Airplane Mode settings (direct toggle is restricted to system apps).
26. `get_battery_status` — Reads battery percentage, charging status, and health.
27. `get_storage_info` — Reads internal storage total/available/used capacity.
28. `get_device_info` — Reads device model, manufacturer, and Android version.
29. `open_app` — Launches an installed app by common name or package name and verifies foreground launch when Accessibility is enabled.
30. `open_camera` — Opens the device camera app.
31. `open_settings` — Opens an allowlisted Android Settings screen (`wifi`, `bluetooth`, `display`, `sound`, `battery`, `storage`, `accessibility`, `overlay`, `apps`, `notifications`, `location`, `privacy`, `security`, `date`, `about`, `main`).
