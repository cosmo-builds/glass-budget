# Fils for Android

The Android app runs the **exact same `app.html`** as the iOS app and the
web version. At build time Gradle copies `../app.html` (and the existing
app icon) into the Android project, so there is only one copy of the app
to maintain. Edit `app.html`, push, and a new APK is built automatically.

## Download the APK (free, GitHub Actions)

1. Open the **Actions** tab of this repository.
2. Open the latest **Build Android APK** run.
3. At the bottom, under **Artifacts**, download **Fils-android-apk**.
4. Unzip it and install **Fils-3.7.apk** on your phone
   (allow "install unknown apps" for your browser/file manager if asked).

To build on demand: Actions -> Build Android APK -> **Run workflow**.
The workflow also runs automatically when `app.html` or `android/` changes.
Artifacts are kept for 90 days.

## First launch

- **Allow notifications** when asked.
- **Allow exact alarms** when asked, so reminders arrive at the time set
  in Fils settings instead of a few minutes late. You can change this later
  in Android Settings -> Apps -> Fils -> Alarms & reminders.
- If notifications still arrive late, set Fils battery usage to
  **Unrestricted** (some phone brands delay background alarms).

## Notification automation

Everything is on-device; no server. `app.html` syncs its state to the
native shell on every save, and the shell schedules alarms from your
in-app settings:

| In-app setting | Android notification |
| --- | --- |
| Daily reminder + reminder time | Daily at that time; mentions whether anything was logged today |
| Daily summary + summary time | Daily at that time, with today's spent / received totals |
| Weekly summary | Sundays at the summary time, last 7 days' totals |
| Recurring alerts | 09:00 the day before each recurring payment is due (or immediately if it is due today/tomorrow) |
| Budget alerts + alert threshold | Once per month per category at the threshold (default 80%) and again at 100% |

Alarms re-arm after each firing, after reboot, after an app update, and
after time-zone changes. Summary text is computed when the alarm fires,
from the latest data synced from the app.

## Also included

- Native bridges app.html already expects: haptics, backup export via the
  share sheet, receipt-image sharing, and state sync.
- **Settings -> Security -> Biometric lock** is a native Android biometric lock (no Face ID / Shortcuts guide in the APK; Settings -> Automation shows the Android guide)
  (fingerprint / face, with device PIN fallback). It locks on launch and
  after 30 seconds in the background.
- Automation: `fils://add?amount=25&merchant=Coffee` (Tasker / MacroDroid, NFC, widgets) opens the add sheet prefilled; see Settings -> Automation in the app. `amm://add` also works.
- Backup import through the system file picker.

## Signing note

The CI APK is signed with a debug key so it installs directly without any
paid account or keystore setup. Each CI run generates a fresh debug key,
so Android may refuse to install a newer APK over an older one
("app not installed" / signature mismatch). If that happens, export a
backup in Fils first, uninstall the old app, install the new APK, then
import the backup. For seamless updates later, create a release keystore,
store it as a GitHub Actions secret, and sign the release build with it.

## Build locally

Requires JDK 17 and Gradle 8.9 (or open `android/` in Android Studio):

```sh
cd android
gradle :app:assembleRelease
# APK: app/build/outputs/apk/release/app-release.apk
```

Package: `com.ajmal.glassbudget` (same as iOS) - Version 3.6 (29) -
Min Android 9 (API 28), target Android 15 (API 35).
