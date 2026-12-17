# Forwarder Agent - Android Studio Project

Ready-to-build Android project for **Forwarder Agent** (PipraPay 3.0.0 companion app).

## Features Included

- **Auto Sync & Manual Sync**: Switch between automatic immediate SMS syncing and manual outbox syncing (`Sync now` / `Manual Sync now`).
- **EBL PLC Support**: `EBL PLC` is included in the allowed senders list and verifies incoming SMS contain `credited with BDT XXXX`.
- **Order Amount Check & Match**: Optional Order Amount (BDT) filter to verify incoming SMS payment amounts match before forwarding.
- **Offline Outbox & Retry**: SQLite queue with SHA-1 deduplication, JobScheduler retry, and reboot persistence.

## Building the APK in Android Studio

1. Open the `ForwarderAgent` folder in **Android Studio**.
2. Wait for Gradle Sync to finish (AGP `8.5.2`, Gradle `8.7`, `compileSdk 34`).
3. Click **Build > Build Bundle(s) / APK(s) > Build APK(s)**.
4. The APK will be generated at `ForwarderAgent/app/build/outputs/apk/debug/app-debug.apk`.
