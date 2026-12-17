# Forwarder Agent - Web Companion for PipraPay 3.0.0

Web companion application for forwarding payment SMS (bKash, Nagad, Rocket, Upay, Tap, Cellfin, OK Wallet, mCash, Pathao Pay, TeleCash, Ipay) to a self-hosted **PipraPay 3.0.0** server using PipraPay's `action-companion` endpoints.

## Running locally

```bash
npm install
npm run dev
```

The app runs on `http://0.0.0.0:3000` with an Express backend proxy (`/api/companion`) so browser requests to your PipraPay server work without CORS issues.

## Features

- **Pairing**: Paste a PipraPay QR payload (`<site_url>----<otp>`) or enter Site URL, one-time password, and device name manually (`login`).
- **Sender whitelist**: Fetches allowed payment sender IDs from `sms-transmit-sender` (with built-in PipraPay 3.0.0 defaults).
- **Local outbox & deduplication**: Persists queued messages in `localStorage` with `sender + SHA-1(body)` deduplication and retry tracking.
- **Dashboard**: View Waiting / Delivered / Issues counts, inspect recent activity, refresh server counts (`account-information`), clear server data (`delete-sms-data`), or queue & forward payment SMS directly (`sms-transmit-bulk`).
