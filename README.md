# PayLift

PayLift is an Android ride-hailing project for Dehradun with **two apps**: a **passenger app** for booking rides and a **driver app** for accepting them. Both talk to the **PayLift backend**, which controls rides, fares and wallet balances.

> **Status: a working demonstration, not a production service.** Maps, place search and routing use real OpenStreetMap data. OTP codes, payments, SOS text messages and extra "simulated pilots" are **simulated** in the demo: no SMS is sent and no real money moves. See [Production readiness](#production-readiness).

## Contents
1. [Architecture](#architecture)
2. [Download the Passenger App](#a-paylift-passenger-app)
3. [Download the Driver App](#b-paylift-driver-app)
4. [Installation guide](#installation-guide)
5. [Backend setup](#backend-setup)
6. [Demo login credentials](#demo-login-credentials)
7. [Complete ride demonstration](#complete-ride-demonstration)
8. [API configuration](#api-configuration)
9. [Features](#features)
10. [Testing results](#testing-results)
11. [Known limitations](#known-limitations)
12. [Production readiness](#production-readiness)
13. [Troubleshooting](#troubleshooting)
14. [Repository layout](#repository-layout)

## Architecture

```
 Passenger phone                  Computer (Windows/macOS/Linux)               Driver phone
┌──────────────────┐   USB/Wi-Fi  ┌──────────────────────────────┐  USB/Wi-Fi ┌──────────────────┐
│ PayLift          │ ── adb ────► │ PayLift backend (Node.js)    │ ◄── adb ── │ PayLift Driver   │
│ (passenger app)  │   reverse    │ port 8080, SQLite database   │  reverse   │ (driver app)     │
└──────────────────┘              │ rides · ledger · auth · SOS  │            └──────────────────┘
                                  └──────────────┬───────────────┘
                                                 │ internet
                          OpenStreetMap: Photon (search), OSRM (routes), OpenFreeMap (map tiles)
```

- **Android:** Kotlin, Jetpack Compose and MVVM. Gradle modules: `:app` (passenger), `:driver` (driver) and `:core` (shared networking, sign-in, map and push code).
- **Backend:** Node.js with no third-party packages and a built-in SQLite database. Wallet money is kept in an immutable ledger in whole paise, and only the backend can change balances.
- **Providers:** OTP, payments, push, SOS and maps sit behind replaceable adapters, so real services can be configured without code changes. See [API configuration](#api-configuration).

---

## Downloads

Both apps are in the GitHub release **[v2.0.0-demo](https://github.com/IndiaTiger/Paylift-android-APP/releases/tag/v2.0.0-demo)**. They are **debug-signed demo builds** that connect to the demo backend on your computer. They don't work without it. Follow the [installation guide](#installation-guide).

### A. PayLift Passenger App

<img src="docs/screenshots/passenger-booking.png" width="220" alt="Passenger app: map with route, pickup, destination and fares"> <img src="docs/screenshots/passenger-driver-arrived.png" width="220" alt="Passenger app: driver arrived, showing the start PIN"> <img src="docs/screenshots/passenger-receipt.png" width="220" alt="Passenger app: trip completed receipt">

The app passengers use to choose a pickup and destination on a live map, see the road route and fares, book a ride, follow the driver, and pay from the in-app wallet.

### [⬇️ Download PayLift Passenger App (APK)](https://github.com/IndiaTiger/Paylift-android-APP/releases/download/v2.0.0-demo/PayLift-Passenger-Demo.apk)

| | |
|---|---|
| File | `PayLift-Passenger-Demo.apk` |
| App name / package | PayLift / `com.aistudio.paylift.rhwe` |
| Version | 1.0 (version code 1), release `v2.0.0-demo` |
| Size | 71,829,355 bytes (68.5 MiB) |
| SHA-256 | `37ff97fb97649c77b04ed8061cd8a19261cb87ef1e65c923e51f01488bbf1ceb` |
| Requires | Android 7.0 or newer, and the [backend](#backend-setup) running on a computer |

**Install:** see [Installation guide](#installation-guide). **Sign in:** phone `9999999999`, OTP `123456` (simulated, no SMS is sent).

**Passenger features**
- Live OpenStreetMap map: long-press to set pickup and destination, or search by place name.
- Real road distance, travel time and route line, with fares for each vehicle type.
- Wallet with simulated top-ups. The fare is held when you book and charged when the trip ends.
- Live driver details, a 4-digit start PIN, in-app chat and a trip receipt showing the driver's 85% share.
- Ride history, ratings, profile, emergency contact and an SOS button (simulated in the demo).

### B. PayLift Driver App

<img src="docs/screenshots/driver-ride-request.png" width="220" alt="Driver app: new ride request with route and earnings"> <img src="docs/screenshots/driver-home.png" width="220" alt="Driver app: online, with recent trips">

A separate app for registered drivers: go online, share location, receive ride requests, and take a trip from pickup to completion.

### [⬇️ Download PayLift Driver App (APK)](https://github.com/IndiaTiger/Paylift-android-APP/releases/download/v2.0.0-demo/PayLift-Driver-Demo.apk)

| | |
|---|---|
| File | `PayLift-Driver-Demo.apk` |
| App name / package | PayLift Driver / `com.aistudio.paylift.rhwe.driver` |
| Version | 1.0 (version code 1), release `v2.0.0-demo` |
| Size | 62,834,006 bytes (59.9 MiB) |
| SHA-256 | `9b5ad8dce2a173bf52ee70385e5d51b4ec4a71be83afc6cf61100c2a031d5a8a` |
| Requires | Android 7.0 or newer, location turned on, and the [backend](#backend-setup) running on a computer |

**Install:** see [Installation guide](#installation-guide). **Sign in:** phone `0000000105`, then the 6-digit code shown on screen (simulated, no SMS is sent).

**Driver features**
- Sign-in only for drivers registered on the backend. Other numbers are refused.
- Go online or offline. While online, the phone's location is shared through a foreground service.
- Ride requests show pickup, destination, distance, time and your earnings. Accept or reject within the time limit (30 seconds by default), after which the ride goes to another driver.
- Trip steps: start driving, arrive, check the passenger's 4-digit PIN, start the trip and complete it.
- In-app chat with the passenger, and recent trips with earnings. Payouts are not handled in the app.

> **Older offline demo:** release [`v1.0.0-demo`](https://github.com/IndiaTiger/Paylift-android-APP/releases/tag/v1.0.0-demo) and [`demo/PayLift-Updated-Demo.apk`](./demo/PayLift-Updated-Demo.apk) contain a passenger-only demo that runs entirely on the phone, with no backend and no driver app. Everything in it is simulated. It is unchanged; see [`demo/README.md`](./demo/README.md).

---

## Installation guide

You need: **two Android phones** (recommended), **one computer**, **USB cables** (or Wi-Fi debugging on Android 11+), and an internet connection for the maps.

> **Why two phones?** A driver must accept a ride request within 30 seconds. With both apps on one phone you have to switch apps quickly. Two phones make the demo much easier.

> **How the phones reach the computer:** these demo apps are fixed to the address `http://127.0.0.1:8080/`. Android's `adb reverse` command forwards that address on each phone to port 8080 on the computer. The apps **cannot** use the computer's Wi-Fi IP address (such as `192.168.1.20`) directly, because the demo builds only allow unencrypted HTTP to local addresses. See [Network setup](#network-setup-for-two-phones).

### Step 1. Download the apps
1. Open https://github.com/IndiaTiger/Paylift-android-APP.
2. Scroll to **[Downloads](#downloads)**.
3. Under **A. PayLift Passenger App**, tap or click **Download PayLift Passenger App (APK)**.
4. Under **B. PayLift Driver App**, tap or click **Download PayLift Driver App (APK)**.

You can download directly on each phone. If you download on a computer, copy the passenger APK to the first phone and the driver APK to the second, using a USB cable (phone in **File transfer** mode) or a cloud drive.

### Step 2. Install the apps
1. **Phone 1 (passenger):** open **Files** or **Downloads**, tap `PayLift-Passenger-Demo.apk`, and tap **Install**.
2. **Phone 2 (driver):** tap `PayLift-Driver-Demo.apk` and tap **Install**.
3. If Android says installing from this source isn't allowed, tap **Settings**, turn on **Allow from this source** for your browser or Files app, then go back and tap **Install**.
4. If Google Play Protect warns about an unknown app, tap **More details**, then **Install anyway**. This happens because demo builds are signed with a development key, not a Play Store key.

Alternatively, with the phone connected over USB (Step 3), install from the computer: `adb install PayLift-Passenger-Demo.apk` or `adb install PayLift-Driver-Demo.apk`.

### Step 3. Connect the phones to the computer
1. On the computer, install **Android SDK Platform-Tools**, which provides `adb`: https://developer.android.com/tools/releases/platform-tools. On Windows, unzip it (for example to `C:\platform-tools`) and run the commands from that folder in PowerShell as `.\adb`.
2. On each phone, turn on **Developer options**: **Settings > About phone**, then tap **Build number** seven times.
3. In **Settings > System > Developer options**, turn on **USB debugging**.
4. Connect each phone by USB and tap **Allow** on the "Allow USB debugging?" prompt.
5. On the computer, run `adb devices`. Both phones should be listed as `device`.

Then follow [Backend setup](#backend-setup) and the [Complete ride demonstration](#complete-ride-demonstration).

---

## Backend setup

### Requirements
| Item | Requirement |
|---|---|
| Node.js | **22.13 or newer** (tested with Node 24). Download the LTS version from https://nodejs.org |
| Backend folder | [`updated-version/backend`](./updated-version/backend) |
| Dependencies | **None.** The backend uses only Node's built-in modules, so `npm install` isn't needed |
| Port | 8080 |
| Internet | Needed for maps, place search and routing (OpenStreetMap) |

### Start the demo server
1. Download this repository: **Code > Download ZIP** and unzip it, or run `git clone https://github.com/IndiaTiger/Paylift-android-APP.git`.
2. Open a terminal (PowerShell on Windows) in the backend folder:
   ```powershell
   cd Paylift-android-APP\updated-version\backend
   ```
3. Start the demo server:
   ```powershell
   npm run start:demo
   ```
4. Leave this window open. Check that it's running by opening http://127.0.0.1:8080/config in a browser on the computer. It should show `"otpDelivery":"simulated"` and `"testMode":true`.

To stop the server, press **Ctrl+C**. Signing keys are regenerated at every start, so sign in again on both phones after a restart.

### Environment configuration
`npm run start:demo` reads [`backend/demo.defaults.env`](./updated-version/backend/demo.defaults.env), then `backend/.env` if it exists. **No account or credentials are needed for the demo.** The main demo settings are:

| Setting | Demo value | Meaning |
|---|---|---|
| `PORT` / `HOST` | `8080` / `0.0.0.0` | Where the server listens |
| `DATABASE_FILE` | `data/paylift-demo.db` | Local SQLite database |
| `AUTH_PROVIDER` | `dev` | **Simulated OTP**, no SMS |
| `PAYMENT_PROVIDER` | `test` | **Simulated payments**, no real money |
| `MAPS_PROVIDER` | `osm` | **Real** OpenStreetMap search and routing |
| `SOS_PROVIDER` | `simulated` | **No SOS message is sent** |
| `DEV_PILOT_SIMULATOR` | `true` | Adds simulated pilots when no real driver is available |
| `DEMO_LOGIN_PHONE` / `DEMO_LOGIN_OTP` | `+919999999999` / `123456` | Fixed passenger demo login |
| `DEMO_DRIVER_PHONE` | `+910000000105` | The registered demo driver |

To change a value, create `backend/.env` containing only that setting. For example, `OFFER_TIMEOUT_SEC=60` gives drivers 60 seconds to accept. `.env` is git-ignored; never commit it.

### Network setup for two phones
With the server running and both phones listed by `adb devices`, connect each phone to port 8080:

```powershell
adb devices                                   # note each phone's serial number
adb -s <PASSENGER_SERIAL> reverse tcp:8080 tcp:8080
adb -s <DRIVER_SERIAL> reverse tcp:8080 tcp:8080
adb -s <PASSENGER_SERIAL> reverse --list      # should show tcp:8080 tcp:8080
```

With only one phone connected, `adb reverse tcp:8080 tcp:8080` is enough.

- **Check from each phone:** open Chrome on the phone and visit `http://127.0.0.1:8080/config`. If it shows the same JSON as on the computer, the app will connect.
- **Run `adb reverse` again** after unplugging a phone, restarting it, or restarting `adb`.
- **Without USB cables (Android 11+):** in **Developer options > Wireless debugging**, tap **Pair device with pairing code**. On the computer, run `adb pair <IP>:<PAIRING_PORT>` and then `adb connect <IP>:<PORT>`, using the values shown on the phone. The phone and computer must be on the **same Wi-Fi network**, and that network must let devices see each other (guest and campus networks often don't). Then run the `adb reverse` commands above.
- **Firewall:** `adb reverse` doesn't need port 8080 opened in Windows Firewall, because the traffic goes through adb. Wireless debugging needs the phone and computer to reach each other on the Wi-Fi network.
- **Using the computer's LAN IP instead:** the published demo APKs can't do this. For phones to connect over a network, deploy the backend at an HTTPS address (`BACKEND_BASE_URL`) and rebuild the apps from source. See [`updated-version/docs/API_CONFIGURATION_GUIDE.md`](./updated-version/docs/API_CONFIGURATION_GUIDE.md).
- **Emulator:** the same APKs work on an Android emulator after `adb -e reverse tcp:8080 tcp:8080`.

---

## Demo login credentials

> **Demo only.** These logins work only with the demo backend (`npm run start:demo`). Production refuses demo settings.

| App | Phone number | OTP / code | Is an SMS sent? |
|---|---|---|---|
| **Passenger** (PayLift) | `9999999999` | `123456` (fixed) | **No.** Simulated; the screen says no SMS was sent |
| **Driver** (PayLift Driver) | `0000000105` | The 6-digit code shown on screen after **Send code** ("Simulated OTP …") | **No.** Simulated |

- Enter the 10-digit number without `+91`; the app adds it.
- **Trip start PIN:** when the driver arrives, the passenger app shows a 4-digit **PIN** (for example `PIN 0342`). The driver enters it in the driver app to start the trip. It's different for every ride.
- Only registered drivers can sign in to the driver app. Other numbers are told they aren't a registered driver, and no account is created.

---

## Complete ride demonstration

**Preparation**
1. **Start the backend:** run `npm run start:demo` in `updated-version/backend` ([Backend setup](#backend-setup)).
2. Run the `adb reverse` commands for both phones ([Network setup](#network-setup-for-two-phones)).
3. On both phones, turn on **Location** and allow PayLift to use it. Keep the two phones close together, because a driver only receives rides with a pickup within 10 km.

**Driver phone**

4. Open **PayLift Driver**. Enter `0000000105`, tap **Send code**, enter the simulated code shown on screen, and sign in.
5. Tap **Go online** and allow location and notifications. It should say **"You're online. Waiting for ride requests."**

**Passenger phone**

6. Open **PayLift**. Enter `9999999999`, tap **Send code**, enter `123456`, and sign in.
7. Open **Wallet** and tap **+₹500** to add simulated test money. The wallet starts at ₹0.
8. Go back to **Ride**. **Select the pickup:** long-press the map, or tap the pickup field and search.
9. **Select the destination** the same way.
10. **Check the route and estimated fare:** a blue road route appears with the distance (for example `1.7 km road`), the time, and fares for each vehicle type.
11. **Book the ride:** choose a vehicle and tap **Confirm**. The fare is held from the wallet.

**Driver phone**

12. **Receive the ride request:** "New ride request" appears with pickup, destination and your earnings.
13. **Accept the ride** within 30 seconds; otherwise it goes to a simulated pilot.
14. Tap **Start driving**, then **I've arrived**.
15. **Enter the passenger's PIN:** read the 4-digit PIN from the passenger phone, type it, and tap **Check code**.
16. **Start the trip:** tap **Start trip**. Both phones show the trip in progress.
17. **Complete the trip:** tap **Complete trip**.

**Check the results**

18. **Passenger wallet and history:** the passenger app shows **Trip Completed & Settled** with the fare, the driver's 85% share and the 15% platform fee. The wallet goes down by the fare (for example ₹500 → ₹396.99, shown as ₹397). The ride appears in **Activity**.
19. **Driver trip history:** the driver app's **Recent trips** list shows the ride as **Completed** with the driver's earnings.

**What is simulated:** the OTP codes, the ₹500 top-up and the wallet payment (test money only), and the SOS button (nothing is sent). The map, place search and route are real OpenStreetMap data. The driver's position on the passenger's map comes from the driver phone's real location. This exact flow was run on an Android emulator with the APKs above (fare ₹103.01, driver share ₹83.39).

---

## API configuration

The professor can connect real providers **without changing code**. Server secrets go only in `updated-version/backend/.env`. The Android apps receive **public** values only, at build time. **Never put private credentials in this README, in Git, or in an APK.**

| Service | Where | Settings |
|---|---|---|
| Backend base URL | Android build | `BACKEND_BASE_URL` (must be `https://` for release builds) |
| Twilio Verify (real OTP by SMS) | Backend | `AUTH_PROVIDER=twilio-verify`, `TWILIO_ACCOUNT_SID`, `TWILIO_AUTH_TOKEN`, `TWILIO_VERIFY_SERVICE_SID` |
| Firebase notifications | Backend + Android | Backend: `NOTIFICATION_PROVIDER=fcm`, `FCM_SERVICE_ACCOUNT_FILE` (keep the file outside the repository). Android: `FIREBASE_APP_ID`, `DRIVER_FIREBASE_APP_ID`, `FIREBASE_API_KEY`, `FIREBASE_PROJECT_ID`, `FIREBASE_SENDER_ID` |
| Google Maps (in-app map) | Android build | `MAP_PROVIDER=google`, `MAPS_API_KEY` |
| Google Places and routing | Backend | `MAPS_PROVIDER` and `MAPS_SERVER_KEY` (a separate, server-restricted key), or your own `PHOTON_URL` / `OSRM_URL` |
| SOS text messages | Backend | `SOS_PROVIDER=twilio-sms`, `SOS_SMS_FROM`, plus the Twilio account SID and token |
| Server security | Backend | `JWT_SECRET`, `OTP_PEPPER`, `ADMIN_API_TOKEN` |
| **Razorpay payment gateway** | Backend + Android | **To be integrated and configured by the professor with their own credentials.** The adapter and empty configuration placeholders are in place. No Razorpay credentials are included, and the integration hasn't been verified with a live account |

- Start here: **[API configuration guide](./updated-version/docs/API_CONFIGURATION_GUIDE.md)**: every setting, where it goes, and how to test each provider.
- [API integration guide](./updated-version/docs/API_INTEGRATION_GUIDE.md): what each integration does and its current status.
- [API reference](./updated-version/docs/API.md): backend endpoints.
- [Production readiness](./updated-version/docs/PRODUCTION_READINESS.md): what remains before launch.

Templates: [`backend/.env.example`](./updated-version/backend/.env.example), [`backend/.env.sandbox.example`](./updated-version/backend/.env.sandbox.example) and [`local.properties.example`](./updated-version/local.properties.example). After adding Android values, rebuild the apps from source (see [`updated-version/README.md`](./updated-version/README.md)).

**SOS safety:** with live Twilio credentials, SOS texts a real person, so test with your own second phone as the emergency contact. SOS never contacts emergency services (112).

---

## Features

| Area | Status in the demo |
|---|---|
| Live map, place search, road routing | **Real** (OpenStreetMap: OpenFreeMap tiles, Photon search, OSRM routes) |
| Passenger booking, fares, ride tracking, PIN, chat, receipts, history | Working with the backend |
| Driver app: sign-in, online/offline, location, accept/reject, offer timeout and reassignment, trip steps, history | Working with the backend |
| Wallet and ledger: integer paise, fare holds, refunds on cancellation, audit | Working; top-ups are **simulated** test money |
| OTP sign-in with rotating, encrypted sessions | Working; OTP is **simulated** (Twilio Verify ready to configure) |
| SOS with the phone's own location | Working; the message is **simulated** (Twilio SMS ready to configure). Never claims emergency services were contacted |
| Push notifications | Ready to configure (Firebase); not active in the demo |
| Simulated pilots | Demo only; refused in production |

## Testing results

| Check | Result |
|---|---|
| Backend tests (API, ledger, rides, auth, push, SOS, providers) | **91/91 passed** |
| Android tests, none skipped | **95/95 passed** (passenger 84, driver 7, shared core 4) |
| UI screenshot regression and lint | Passed; 0 lint errors |
| GitHub Actions CI on the merged code | Backend, passenger app, and driver app + shared core jobs all passed |
| End-to-end ride on an Android emulator with the two v2.0.0-demo APKs | Passed: simulated top-up, map picks, 1.7 km route, offer, accept, PIN, completion, receipt and driver history |
| Secret scan of source and APKs | Clean for known key formats |

Details: [`updated-version/docs/TEST_REPORT.md`](./updated-version/docs/TEST_REPORT.md).

## Known limitations
- **Not yet tested on physical phones.** The ride flow was verified on an emulator. Practise once on the phones you'll use.
- The demo APKs need a computer running the backend, plus `adb reverse`. They can't connect over Wi-Fi by IP address. They are debug-signed, not Play Store builds.
- The APKs are large (60–70 MB), mostly because of the map's native libraries.
- New drivers show a 0.0 rating, and driver ratings aren't calculated yet.
- Twilio, Firebase and Google Maps have been tested only against local stand-ins, not real accounts. Razorpay is left for the professor.
- Nobody is alerted when a passenger uses SOS; operators would have to check a list.

## Production readiness

**Not production-ready.** It's ready to demonstrate and to configure with real providers. Before launch, it still needs: verified real Twilio, Firebase, Google and Razorpay accounts; HTTPS hosting with managed secrets, backups and monitoring; release signing and Google Play review; staffed SOS alerting; driver checks; legal, wallet-regulation (RBI/PPI), privacy and security reviews; and the remaining blockers listed in [`PRODUCTION_READINESS.md`](./updated-version/docs/PRODUCTION_READINESS.md).

---

## Troubleshooting

| Problem | What to do |
|---|---|
| **App can't connect to the backend** | 1) Check that the backend window is still running. 2) Run `adb -s <SERIAL> reverse tcp:8080 tcp:8080` again for that phone. 3) On the phone, open `http://127.0.0.1:8080/config` in Chrome; it must show JSON. 4) The demo APKs can't use the computer's IP address, so use `adb reverse`. |
| **Demo server is not running** | Open http://127.0.0.1:8080/config on the computer. If it doesn't load, run `npm run start:demo` in `updated-version/backend`. "npm is not recognized" means Node.js isn't installed, or the terminal was opened before installing it. If Node reports an unknown option or `node:sqlite` is missing, Node is older than 22.13. |
| **Port 8080 is already in use** | Another program is using it. Close it, or create `backend/.env` with `PORT=9090` and run `adb reverse tcp:8080 tcp:9090`. The apps always use 8080 on the phone. |
| **Login OTP not working** | Passenger: use exactly `9999999999` and `123456`. Driver: use the code shown on the driver screen after **Send code**. If the backend was restarted, request a new code. Repeated wrong codes trigger a temporary limit; wait a few minutes. That limit is a demo safeguard, not a fault. |
| **"Not a registered driver"** | Only `0000000105` is registered in the demo, so passenger numbers can't sign in to the driver app. This is intended. |
| **Driver doesn't receive ride requests** | The driver must be **online**, with location on and permission granted, within **10 km** of the pickup, and must have sent a location update in the last 2 minutes. If the driver doesn't accept within 30 seconds, the ride goes to a simulated pilot; that's expected, so book again. Keep the driver app open on screen during the demo. |
| **Map doesn't load** | The map needs internet on the phone, because tiles come from OpenFreeMap. Check mobile data or Wi-Fi, then reopen the app. If search or routes fail, the computer probably has no internet, because the backend fetches them. |
| **APK installation blocked** | Allow **Install unknown apps** for the app you opened the file from (Settings > Apps > Special app access). For a Play Protect warning, choose **Install anyway**. "App not installed" usually means there isn't enough storage, or an incompatible earlier copy is installed; uninstall the old PayLift app first. |
| **Firewall** | Not needed for `adb reverse` over USB. For wireless debugging, allow `adb.exe` when Windows asks, and use a private (not guest) Wi-Fi network. |
| **Two phones can't communicate** | They don't talk to each other directly; both talk to the backend. Make sure **both** phones appear in `adb devices` and each has its own `adb reverse`, then check `/config` in Chrome on each phone. |
| **Everyone is signed out after a restart** | Expected: the demo server creates new signing keys at every start. |

**Demo limitations versus real errors:** simulated OTPs, test-money top-ups, simulated SOS, simulated pilots taking unanswered rides, and sign-outs after a restart are **expected demo behaviour**. A crash, a wallet balance that doesn't match the receipt, or a trip stuck after the driver completes it would be **real errors**. Please report them with the backend window's output.

## Repository layout

| Path | Contents |
|---|---|
| [`updated-version/`](./updated-version) | Current project: passenger app (`app/`), driver app (`driver/`), shared code (`core/`), backend (`backend/`) and docs (`docs/`). Build instructions: [`updated-version/README.md`](./updated-version/README.md) |
| [`original-version/`](./original-version) and the root `app/` | The original PayLift project, kept unchanged for comparison |
| [`docs/ORIGINAL_VS_UPDATED.md`](./docs/ORIGINAL_VS_UPDATED.md) | Comparison of the two versions |
| [`docs/screenshots/`](./docs/screenshots) | Screenshots used in this README |
| [`demo/`](./demo) | The older offline passenger demo APK (v1.0.0-demo) |
