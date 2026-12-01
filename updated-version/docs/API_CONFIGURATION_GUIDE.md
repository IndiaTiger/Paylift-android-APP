# API configuration guide

Two places hold configuration. Never mix them.

| | Android app (**public**) | Backend (**private**) |
|---|---|---|
| Template | `local.properties.example` | `backend/.env.example` (production), `backend/.env.sandbox.example` (sandbox) |
| Real file | `local.properties` (git-ignored) | Hosting secret manager, or `backend/.env` for a local demo (git-ignored) |
| Who can read it | Anyone with the APK | Only the server |

Android values resolve in this order: environment variable, `local.properties`, `.env`, `.env.example`. A blank value still counts as set, so delete a line to fall through. Only keys listed in `CLIENT_CONFIG_KEYS` (`app/build.gradle.kts`), plus the debug-only `DEV_BACKEND_BASE_URL`, reach the APK. Rebuild after changing them.

## Where each credential goes

| # | Service | Put it here | Values |
|---|---|---|---|
| 1 | Backend URL | **Android** | `BACKEND_BASE_URL` (`https://` for release) |
| 2 | Session security | **Backend** | `JWT_SECRET`, `OTP_PEPPER` (two different random values, 32+ characters) |
| 3 | OTP: Twilio Verify | **Backend** | `AUTH_PROVIDER=twilio-verify`, `TWILIO_ACCOUNT_SID`, `TWILIO_AUTH_TOKEN`, `TWILIO_VERIFY_SERVICE_SID` |
| 4 | Payments: Razorpay | **Backend** | `PAYMENT_PROVIDER=razorpay`, `PAYMENT_KEY_ID`, `PAYMENT_KEY_SECRET`, `PAYMENT_WEBHOOK_SECRET` |
| 5 | Payments: Razorpay | **Android** | `PAYMENT_PROVIDER=razorpay`. Optional: `PAYMENT_PUBLIC_KEY` (the key **id**) to pin the key |
| 6 | Search, places, routing | **Backend** | `MAPS_PROVIDER=google` + `MAPS_SERVER_KEY`, **or** `MAPS_PROVIDER=osm` + `PHOTON_URL` + `OSRM_URL` |
| 6a | In-app map | **Android** | Google: `MAP_PROVIDER=google` + `MAPS_API_KEY`. MapLibre: `MAP_PROVIDER=maplibre` + `MAP_STYLE_URL` |
| 6b | Push: Firebase | **Backend** | `NOTIFICATION_PROVIDER=fcm`, `FCM_SERVICE_ACCOUNT_FILE` (**private** file, stored outside the repository) |
| 6c | Push: Firebase | **Android** | `FIREBASE_APP_ID` (passenger app), `DRIVER_FIREBASE_APP_ID` (driver app), `FIREBASE_API_KEY`, `FIREBASE_PROJECT_ID`, `FIREBASE_SENDER_ID` |
| 6d | SOS text: Twilio | **Backend** | `SOS_PROVIDER=twilio-sms`, `SOS_SMS_FROM`, and the Twilio account SID and token from row 3 |
| 7 | Operator endpoints | **Backend** | `ADMIN_API_TOKEN` (32+ characters) |
| 8 | Release signing | **Build environment** | `KEYSTORE_PATH`, `STORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` |

Not used yet: `PLACES_API_KEY` and `ROUTING_API_KEY` (Android) are reserved, because one backend key covers search and routing. Use **separate** Google keys for the app (`MAPS_API_KEY`, restricted to the apps) and the backend (`MAPS_SERVER_KEY`, restricted to the server).

## Run the local demo

Needs Node 22.13 or newer. There is nothing to `npm install`.

```bash
cd backend
npm run start:demo
```

This needs no accounts. Maps are real (internet required). OTP, payments, SOS texts and simulated pilots are not. Passenger sign-in: `9999999999` / `123456`.

1. **Emulator:** the debug app already uses `http://10.0.2.2:8080/`.
2. **USB phone:** run `adb reverse tcp:8080 tcp:8080`, then set `DEV_BACKEND_BASE_URL=http://127.0.0.1:8080/` in `local.properties`. Plain HTTP is allowed only in debug builds, and only for local addresses.
3. Build and install both apps: `./gradlew :app:installDebug :driver:installDebug`
4. In **PayLift Driver**, sign in with `0000000105` and the simulated code on screen. Go online near the pickup point: within 10 km, with device location on. On an emulator, set its location first (Extended controls > Location).
5. In **PayLift**, top up and book a ride. The driver gets it before any simulated pilot. If nobody responds within 30 seconds, it goes to another pilot. The driver needs the passenger's 4-digit code to start the trip.

Two phones, or a phone and an emulator, make the clearest demo. Both apps also work on one device, but switch between them quickly because of the 30-second limit.

To use a sandbox, copy `backend/.env.sandbox.example` to `backend/.env`, fill in that provider, and restart. `GET /config` shows which providers are active.

The server listens on all network interfaces, so run the demo only on a trusted network, or set `HOST=127.0.0.1` (the emulator and `adb reverse` still work).

The **demo APK** (`assembleDemo`) is different: it runs fully offline, everything in it is simulated, and it never calls these APIs. To show real APIs, use the **debug** build with the backend.

## Provider setup

### Razorpay (test mode)
1. In the dashboard, switch to **Test Mode** and generate API keys. The key id starts with `rzp_test_`.
2. Set payment capture to **automatic**. PayLift credits only *captured* payments.
3. Add a webhook to `https://<your-backend>/payments/webhook` for `payment.captured`. Choose a secret and use it as `PAYMENT_WEBHOOK_SECRET`. A local demo has no public URL, so it relies on status checks instead; the secret still needs a non-empty value.
4. Set rows 4 and 5 above, then restart the backend and rebuild the app. Pay only with Razorpay's documented test methods.
5. To go live, use `rzp_live_` keys with `NODE_ENV=production`. Test keys are rejected in production, and live keys everywhere else.

### Twilio Verify
1. Create a Verify service with **6-digit** codes. Copy its SID (`VA...`), the account SID and the auth token.
2. Trial accounts can only text verified numbers. Check the geographic permissions and sender rules for your country (India has additional SMS rules).

### Google Maps Platform
1. Create a project with billing, and enable the **Geocoding API** and **Routes API**.
2. Create a server key, restrict it to those APIs and the server's IP address, and set a quota.
3. Check Google's current terms on storing and displaying results. The app's map is not a Google map, and rides store place and route data, so a compliance review (and probably a Google map view) is needed before launch.

### Google map in the apps
1. In the same project, enable **Maps SDK for Android**.
2. Create a separate key. Restrict it to that SDK and to both apps' package names and SHA-1 signing certificates: `com.aistudio.paylift.rhwe` and `com.aistudio.paylift.rhwe.driver`.
3. Set row 6a and rebuild.

### Firebase Cloud Messaging
1. Create a Firebase project and add two Android apps with the package names above. `google-services.json` is not needed; copy the public values into row 6c.
2. Enable the Cloud Messaging API (V1). Create a service account key, keep it outside the repository, and set row 6b to its path.
3. Restart the backend, rebuild both apps, and allow notifications. Push needs a device with Google Play services.

### SOS texts
1. Set row 6d. `SOS_SMS_FROM` must be an SMS-capable Twilio sender approved for your country (India has additional rules).
2. **Testing without sending:** use Twilio's *test* credentials with `SOS_SMS_FROM=+15005550006`. These don't work with Verify, and delivery status isn't available.
3. **With live credentials, SOS texts a real person.** Use your own second phone as the emergency contact.
4. This only texts the emergency contact. Reaching 112 needs an agreement with the authorities.

### Drivers
There is no public driver sign-up. After checking a driver's documents, an operator registers them. Replace the example values:
```bash
curl -X POST https://<your-backend>/pilots -H "X-Admin-Token: <token>" -H "Content-Type: application/json" \
  -d '{"phone":"+91XXXXXXXXXX","name":"Driver Name","vehicleIds":["cab_mini"],"vehicleModel":"Dzire","vehicleColor":"White","licensePlate":"UK07XX0000"}'
```

### OpenStreetMap (Photon + OSRM)
* The public servers are for light demo use, with no uptime guarantee. Search text and coordinates are sent to them, so avoid private addresses in demos.
* Production needs your own (or contracted) servers; the backend refuses the default public ones.
* Keep the "© OpenStreetMap contributors" credit visible. MapLibre shows it behind the info button on the map.
* Debug builds load map tiles from OpenFreeMap. This shares the viewed area and IP address with that service. Release builds never use it unless you set it as `MAP_STYLE_URL`.

## Android permissions

| Permission | Why |
|---|---|
| `INTERNET`, `ACCESS_NETWORK_STATE` | API calls and offline detection |
| `ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION` | Optional "use my location" pickup, requested at runtime |
| `VIBRATE` | Haptic feedback |
| `POST_NOTIFICATIONS` | Optional ride notifications (Android 13+). The passenger app asks only if push is configured |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_LOCATION` | Driver app only: shares location while online, with a visible notification |
| `NFC`, `READ_BASIC_PHONE_STATE` | Added by the Razorpay SDK, not used by PayLift code |

Firebase also adds its own entries, such as `WAKE_LOCK` and a receive permission. The Razorpay SDK also adds startup code that runs when any build opens (including the demo APK), and one exported deep-link screen. Review these and its privacy disclosures before publishing.

## Fail-safe behaviour

* A missing provider returns `503 *_NOT_CONFIGURED`, and the app shows the feature as unavailable. Success is never faked.
* In production, the backend won't start with missing or short signing secrets, test adapters (including simulated SOS), demo logins, the pilot simulator, a demo driver (or a **database** containing demo or simulated drivers), `rzp_test_` keys or the default public OSM servers. Unknown or incomplete providers are rejected in every environment.
* Release builds reject `http://` URLs, test providers and non-live Razorpay key ids. With no credentials at all, they still build.

## After the demonstration

1. Stop the backend.
2. Preview the cleanup, then apply it:
   ```bash
   python scripts/clear_demo_config.py
   python scripts/clear_demo_config.py --apply
   ```
   This deletes local env files, demo data and the `app`, `core` and `driver` build folders (**copy any APK you need first**). It also clears provider settings from `local.properties`. Templates are kept. Files stored elsewhere, such as a database at a custom path or **the Firebase service account key**, are not removed. Delete those yourself.
3. **Revoke or rotate every key in the provider dashboards.** Deleting local files doesn't disable a key.
4. Clear any provider values set as system environment variables, and uninstall test builds from phones.
5. Run `python scripts/secret_scan.py`. It checks current files for known key formats; it does not scan Git history.

If a key is ever committed, revoke it first. Rewriting Git history needs the repository owner's separate approval.
