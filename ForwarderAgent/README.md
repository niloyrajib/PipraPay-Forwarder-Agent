# Forwarder Agent - companion Android app for PipraPay 3.0.0

Forwards payment SMS (bKash, Nagad, Rocket, Upay, Tap, Cellfin, OK Wallet, mCash, Pathao Pay,
TeleCash, Ipay) from an Android phone to your self-hosted **PipraPay 3.0.0** server, so PipraPay
can verify payments automatically.

This is an unofficial companion app. It uses PipraPay's own device API (`action-companion`
endpoints in `pp-content/pp-include/pp-adapter.php`) and does not use PipraPay's name or logo as its brand.

## Using it

1. Install the APK and open it.
2. In PipraPay admin: **Devices -> Connect device**. A QR code and a one-time password appear.
3. In the app tap **Scan QR code** (or type the Site URL and one-time password), then **Connect**.
4. Allow the SMS permissions, and allow background activity when asked.

The phone then forwards each payment SMS within seconds. Anything that can't be delivered
(no internet, server down) is kept in a local queue and retried automatically.

## What the app does

| Feature | Details |
|---|---|
| Pairing | QR (`<site_url>----<otp>`) or manual entry -> `login`; the server returns a device token |
| Live forwarding | `SMS_RECEIVED` receiver -> local queue -> `sms-transmit-bulk`, one SMS per request |
| Sender filter | Only senders from the server's `sms-transmit-sender` list are forwarded (defaults built in) |
| SIM slot | Detected and sent as 1 or 2 (PipraPay's balance verification can require a specific SIM) |
| Offline safety | SQLite outbox, JobScheduler retry with backoff, 15-minute sweep, survives reboot |
| Missed SMS | Inbox scan picks up messages that arrived while the app wasn't running, but only ones received **after** pairing, so old history is never pushed to the server |
| De-duplication | Same sender + same text is queued once; "duplicate" replies from the server are treated as delivered |
| Dashboard | Queue counts, recent activity, server counts (`account-information`), clear server data (`delete-sms-data`) |

## Building the APK

### Option A - Android Studio
Open this folder, wait for Gradle sync, then **Build -> Build APK(s)**.
Output: `app/build/outputs/apk/debug/app-debug.apk`.

### Option B - command line
Needs JDK 17 and the Android SDK (API 34):

```
./gradlew assembleDebug
```

### Option C - GitHub Actions (no local setup)
Push this folder to a GitHub repository. The workflow in `.github/workflows/build-apk.yml`
builds the APK and attaches it as the `ForwarderAgent-apk` artifact on the run.

To install, copy the APK to the phone and allow "Install unknown apps" for your file manager.

## Notes

- The debug build is signed with a debug key. For long-term use create your own release keystore and
  keep it safe, because updates must be signed with the same key.
- The app allows plain `http://` sites (for LAN/test servers). Use `https://` in production.
- Some phone brands (Xiaomi, Oppo, Vivo, Huawei, Samsung) kill background apps aggressively. Besides the
  battery prompt in the app, enable "Autostart" and set battery to "No restrictions" for Forwarder Agent.
- The device token is stored in the app's private storage and used only to talk to your server.
- Messages containing a PipraPay-supported format are parsed **by the server**; the app forwards the raw SMS text.
