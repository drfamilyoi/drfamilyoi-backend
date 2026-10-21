# DFOI-296: local consultation notification configuration fix

## Cause and change

The local backend imported `.env` and Render's `/etc/secrets/.env` as Java
properties. That parser consumes backslash escapes in inline Firebase
service-account JSON, including PEM newline escapes. A diagnostic using the
application's configuration import reproduced invalid JSON before the change.
Failed notification delivery was swallowed while the consultation request itself
was successfully committed. The durable outbox could be delivered later by the
external retry job, obscuring the local sender failure.

Both optional files now use a registered `EnvPropertySourceLoader` that keeps
literal backslashes, reads UTF-8, and supports one `KEY=value` per line with
optional matching outer quotes. Real environment variables retain precedence.
No credentials, schema changes, notification permission changes, or mobile
changes are part of this fix. Notification failures now log only the exception
class, never provider bodies, exception messages, tokens, or request content.

## Verification (20 October 2026)

- Four loader/configuration regressions pass, including real Boot import and
  binding, JSON/PEM escapes, environment precedence, Unicode and safe errors.
- Notification/FCM targeted tests pass (20 tests across six classes).
- Full backend suite: 422 tests, 419 passed, three admin-review failures in
  `PharmacistControllerTest`. Those same three failures reproduce with the old
  application configuration; no admin behavior was changed here.
- Real local Firebase credential JSON and private-key parsing now succeed.
  Google OAuth and a Firebase validate-only request for the retained test
  pharmacist token succeeded without exposing credentials.
- The local backend was restarted on port 8080 with the existing
  `LiveConsultationBackend` launcher, which disables unrelated Spring scheduled
  cleanup. Health returns HTTP 200. PID is saved in ignored
  `target/notification-fix-server.pid`; logs are in ignored `target/` files.
- Two labeled diagnostic notifications referencing the retained pending test
  request was accepted by FCM and found in the pharmacist emulator's Android
  notification tray (`emulator-5556`), absent from the patient emulator. The second
  send was performed after explicitly returning that emulator to the Android
  launcher; its notification count increased from one to two while the launcher
  remained the resumed activity, confirming background display.

An earlier request event's later `SENT` outcome was from the external retry
schedule, not proof of the local fix. The successful diagnostic send is separate
device-delivery evidence. Fresh request creation through the running HTTP backend
and notification-tap navigation still require the user's next manual check.

## Manual continuation

Leave the pharmacist signed in/on duty and the app in the background. Send a fresh
request from the test patient (clear/wait out any existing pending request through
normal UI). Confirm the request notification arrives promptly; tap it and confirm
the correct pharmacist inbox opens. Then repeat after swiping the app away from
Recents. Do not use Android Settings Force stop.

The fix is on backend branch `feature/notification-fix`. No deployment has been
performed. The normal 15-minute request expiry is unchanged.
