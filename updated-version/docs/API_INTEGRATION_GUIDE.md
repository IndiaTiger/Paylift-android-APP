# API integration guide

The full endpoint reference is in [`API.md`](API.md). Credentials are covered in [`API_CONFIGURATION_GUIDE.md`](API_CONFIGURATION_GUIDE.md).

```
Android UI → ViewModel → use case → repository → service interface → PayLift backend → provider adapter → external API
```

The passenger app (`:app`) and driver app (`:driver`) share `:core`, and get all ride and wallet data from the PayLift backend. Only SDKs contact other services: map tiles (Google or MapLibre), Firebase push, and Razorpay (passenger app). Provider secrets never reach the app.

## Status

| Integration | Status |
|---|---|
| OpenStreetMap search, reverse geocoding and routing | **Real.** Checked against the live public services |
| Razorpay backend (orders, signature, capture check, webhook, refunds) | **Implemented.** Tested against a local stub; **awaiting credentials** |
| Razorpay Android checkout | **Implemented.** Its input checks are unit-tested. The payment screen **has not been run**: it needs a device and test keys |
| Twilio Verify | **Implemented.** Tested against a local stub; **awaiting credentials** |
| Google geocoding and routing | **Implemented, not run** against Google; **awaiting a key** |
| In-app map, MapLibre with OpenFreeMap tiles | **Real.** See the [test report](TEST_REPORT.md) |
| In-app map, Google Maps | **Implemented, not run**; **awaiting a key** |
| Firebase push | **Implemented.** Backend tested against a local stub; **awaiting credentials**. Never run on a device |
| SOS text to the emergency contact (Twilio) | **Implemented.** Tested against a local stub; **awaiting credentials** |
| Driver app, synced with passengers through the backend | **Implemented and tested** against the real backend |
| OTP, payments, SOS texts and simulated pilots in the local demo | **Simulated** |
| Everything in the offline demo APK | **Simulated** |
| Ride updates | **Polling**, which push only speeds up |
| Masked calls, contacting 112 or other emergency services, driver payouts, driver document checks | **Not implemented** |

## Payment flow

1. App → `POST /payments/orders`. The backend creates the Razorpay order.
2. App → Razorpay SDK, using the order id and public key id.
3. App → `POST /payments/verify`. The backend checks the HMAC signature, then asks Razorpay whether the payment was **captured**, and compares the amount and currency.
4. Razorpay → `POST /payments/webhook` separately. Both paths share one ledger reference, so a payment is credited only once.
5. If the app or webhook fails, `GET /payments/{id}` asks Razorpay again.

A cancelled or failed attempt leaves a Razorpay order `PENDING`, because it can still be paid later (a delayed UPI confirmation, for example). The simulated gateway closes the order instead.

**Refunds:** the backend reserves the money in the wallet before calling Razorpay. If the call fails, the refund stays pending. **Retry with the same `refundId`**: it reuses Razorpay's idempotency key. A new id can't refund the reserved money again. Processed means Razorpay accepted the refund; the bank transfer can take longer. Refund webhooks aren't handled, so if Razorpay later reports a failure, reconcile it in the dashboard.

**Needs an operator:** a capture with the wrong amount or currency is never credited. Monitor `REJECTED_*` rows in `webhook_events` and resolve them in the dashboard.

## Push notifications

A ride change and its notifications are saved in the same transaction (`notification_outbox`). A background worker then sends them, so a provider outage can't block or lose a ride change. It tries up to 5 times and drops messages older than 10 minutes.

* Delivery is best effort, and `ACCEPTED` means **FCM accepted the message**, not that the phone showed it. The same message can be sent twice, but appears once. Apps always reload from the backend.
* Messages never contain chat text, start codes or locations. The app shows one only if it's for the signed-in user.
* Signing out removes the device. If that fails offline, the app still hides later messages.
* To replace Firebase: implement `PushTokenProvider` (`:core`) and a message receiver, plus a backend sender like `src/providers/fcm.js` with the same `send(token, data)` contract.

## SOS

`POST /safety/sos` records the event before trying to text the emergency contact. `emergencyServicesContacted` is **always false**. The app sends the phone's own location (never the pickup point), or none if it can't get one within 3 seconds.

| `contactStatus` | Meaning |
|---|---|
| `DELIVERED` | Twilio reported delivery. The app treats only this as reaching the contact |
| `ACCEPTED` | Twilio queued it; delivery isn't confirmed |
| `SENDING`, `UNKNOWN` | No confirmed result. An `UNKNOWN` text is not resent, because it may have been sent |
| `FAILED` | Rejected or not delivered |
| `NO_CONTACT`, `INVALID_CONTACT`, `RATE_LIMITED` | Recorded, but no text was sent (limit: 5 texts per 10 minutes) |
| `SIMULATED` | Recorded, but nothing was sent |

With no provider, the event is still recorded and the response is `503 SOS_NOT_CONFIGURED`. An operator's acknowledgement only means someone saw the event, not that help was sent. **Nobody is notified automatically, so someone must monitor `GET /admin/sos`.**

```json
{ "sosId": "sos_1", "recorded": true, "emergencyServicesContacted": false, "contactStatus": "ACCEPTED", "contactPhoneEnding": "3210", "acknowledgedAt": null, "createdAt": 1760000000000 }
```

## Driver workflow

`ASSIGNED → PILOT_ACCEPTED → PILOT_ARRIVING → ARRIVED → OTP_VERIFIED → IN_PROGRESS → COMPLETED`

* Going online needs a location less than `PILOT_LOCATION_MAX_AGE_SEC` old. Drivers whose location goes out of date get no new offers.
* If a driver rejects, ignores or gives up a ride, it returns to the search and isn't offered to them again. The passenger's fare hold doesn't change, and they get a new start code.
* Only the passenger can see the start code. They can see the driver's location only during the ride.
* The simulator never moves a real driver's ride. Driver accounts can't book rides.

## Sample requests and responses

All money is in integer paise (`50000` = ₹500.00). Ids are examples. Every endpoint below except `/auth/*` and the webhook needs `Authorization: Bearer <accessToken>`.

**Request an OTP:** `POST /auth/request-otp`
```json
{ "phone": "+919999999999" }
```
```json
{ "requestId": "otp_ab12", "expiresInSec": 300 }
```
`devOtp` is added only by the simulated provider.

**Verify the OTP:** `POST /auth/verify-otp`
```json
{ "phone": "+919999999999", "requestId": "otp_ab12", "otp": "123456" }
```
```json
{ "accessToken": "<jwt>", "refreshToken": "<token>", "tokenType": "Bearer", "expiresInSec": 900, "isNewUser": true, "user": { "userId": "usr_1", "role": "rider" } }
```
The `user` object is shortened here.

**Create a top-up:** `POST /payments/orders` with the header `Idempotency-Key: topup-<uuid>`
```json
{ "amountPaise": 50000 }
```
```json
{ "paymentId": "pay_1", "provider": "razorpay", "providerOrderId": "order_1", "amountPaise": 50000, "refundedPaise": 0, "currency": "INR", "status": "PENDING", "failureReason": null, "createdAt": 1760000000000, "updatedAt": 1760000000000, "publicKey": "<key id>" }
```

**Verify a payment:** `POST /payments/verify`
```json
{ "paymentId": "pay_1", "outcome": "SUCCESS", "providerPaymentId": "pay_xyz", "signature": "<hmac>" }
```
```json
{ "payment": { "paymentId": "pay_1", "status": "SUCCESS" }, "wallet": { "balancePaise": 50000, "heldPaise": 0, "availablePaise": 50000, "currency": "INR" } }
```
The `payment` object is shortened; it has the same fields as an order, without `publicKey`. `PENDING` means the payment isn't captured yet, and nothing has been credited.

**Razorpay webhook (the fields PayLift uses):** `POST /payments/webhook` with the headers `X-Razorpay-Signature` and `X-Razorpay-Event-Id`
```json
{ "event": "payment.captured", "payload": { "payment": { "entity": { "id": "pay_xyz", "order_id": "order_1", "amount": 50000, "currency": "INR" } } } }
```
```json
{ "ok": true, "duplicate": false, "outcome": "CREDITED" }
```

**Get a route:** `POST /routes`
```json
{ "origin": { "lat": 30.3255, "lng": 78.0436 }, "destination": { "lat": 30.358, "lng": 78.072 } }
```
```json
{ "distanceMeters": 5479, "durationMinutes": 7, "polyline": [{ "lat": 30.32546, "lng": 78.04354 }], "source": "openstreetmap" }
```
The `polyline` is shortened here.

**Get a quote:** `POST /rides/quote`
```json
{ "vehicleId": "cab_mini", "pickup": { "name": "Clock Tower", "lat": 30.3255, "lng": 78.0436 }, "dropoff": { "name": "Rajpur Road", "lat": 30.358, "lng": 78.072 } }
```
The response includes `quoteId`, `route`, `expiresAt` and a `fare` object with `totalPaise`.

**Book the ride:** `POST /rides` with an `Idempotency-Key` header
```json
{ "quoteId": "qt_1", "expectedTotalPaise": 18048 }
```
The response is the ride, including `rideId`, `status` and `startOtp`.

**Error (any endpoint)**
```json
{ "error": { "code": "PAYMENT_PROVIDER_NOT_CONFIGURED", "message": "Payment provider is not configured" } }
```

| Code | Meaning |
|---|---|
| `429 RATE_LIMITED` | Too many `/auth/*` requests from one IP address |
| `502 PAYMENT_UPSTREAM_ERROR`, `OTP_UPSTREAM_ERROR`, `MAPS_UPSTREAM_ERROR` | The provider failed or timed out |
| `502 REFUND_FAILED` | Razorpay reported a failed refund; check the dashboard |
| `409 PROVIDER_CHANGED` | The payment belongs to a different provider. Finish old payments before switching |

## Retries and timeouts

* **App:** retries reads up to twice after a connection error, `502` or `504`. This layer never replays writes; top-ups and bookings are retried with idempotency keys. Only `400`, `401` or `403` during a token refresh signs the user out.
* **Backend:** each provider attempt has an 8-second limit. Only GETs are retried, once.

## Add or replace a provider

| Provider type | Backend | Android |
|---|---|---|
| Payment | Add an adapter like `src/providers/razorpay.js`, and select it in `adapterFor` (`src/payments.js`) | Implement `PaymentCheckout`; select it in the debug and release `VariantModule.kt`; allow it in `verifyReleaseConfig` |
| OTP | Add an adapter like `src/providers/twilio.js`, and select it in `src/auth.js` | None |
| In-app map | None | Implement `MapRenderer` and select it in `MapRenderers` (`:core`) |
| SOS | Add the provider to `src/sos.js` | None |
| Search and routing | Implement `geocode`, `reverseGeocode` and `route`, and select it in `src/locations.js` | None |
| Push | Add a sender like `src/providers/fcm.js`; select it in `src/server.js` and allow it in `register` (`src/notifications.js`) | Implement `PushTokenProvider` and a message receiver |

For any provider, also add its name to `SUPPORTED` in `src/config.js`, validate its settings there, add placeholders to the templates, and write tests like those in `test/providers.test.js`. Add new Android keys to `CLIENT_CONFIG_KEYS` only if they are safe to make public.
