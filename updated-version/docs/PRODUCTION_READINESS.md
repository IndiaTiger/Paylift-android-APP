# Production readiness

Status: **NOT PRODUCTION READY.** It is ready to demonstrate and configure. Live providers (other than OpenStreetMap) and deployment have not been verified. See the [integration status](API_INTEGRATION_GUIDE.md), [credential setup](API_CONFIGURATION_GUIDE.md) and [test results](TEST_REPORT.md).

## Implemented and tested
* **Wallet and payments:** server-side ledger in integer paise, with immutable entries and fare holds. No client endpoint can set a balance; the simulated gateway can add test money only outside production. A read-only audit checks wallets and held funds.
* **Rides:** guarded state changes, one active ride per passenger and driver, start-code lockout, and recovery after process death.
* **Driver app:** sign-in, availability, location sharing, accept, reject, offer expiry, the full trip, messages and history. Passenger and driver stay in sync through the backend.
* **Maps:** real MapLibre map with location picking, route and markers (debug build), behind a replaceable interface.
* **Sessions:** rotating refresh tokens with reuse detection, Keystore-encrypted storage, and limits per phone, code and IP.
* **Push and SOS backends:** tested against local stubs, not real providers. SOS never claims that emergency services were contacted.
* **Demo separation:** production rejects test providers, demo settings, and databases containing simulated or demo drivers. Release files contain no test gateway, demo engine, HTTP logging, emulator address or demo map URL.

## Awaiting credentials
Twilio Verify, Twilio SOS texts, Firebase push, and Google Maps, search and routing. Razorpay is left for the professor. Test each one with a real sandbox account, on real phones, before launch.

## Needs external deployment or approval
1. HTTPS hosting, managed secrets, database backups, monitoring and alerts.
2. Release signing, Google Play accounts and review (including the driver app's location foreground service).
3. Twilio sender registration for India, and an authorised route to 112 if SOS must reach emergency services.
4. Driver licence, vehicle and background checks, plus transport and insurance compliance.
5. Wallet regulation (RBI/PPI), privacy, legal, accessibility and independent security reviews.
6. Production map tiles, with a visible credit.

## Remaining blockers
* **Nobody is alerted to an SOS.** Operators must poll `GET /admin/sos`. Set up staffed alerting, or don't launch SOS as a safety feature.
* There is no operator dashboard, driver payout system, masked calling, or way to suspend a driver.
* Completing a trip doesn't check that the driver is near the destination, and reported locations can be faked.
* SQLite, the push worker and the rate limits suit **one** server process. Running several needs a shared database, worker and limiter.
* Push notifications use a generic icon and can arrive late or not at all. Android can also stop the driver's location service.
* Release builds were opened only to the sign-in screen, before the final map marker fix. The final release files were built but not run, and the map has **never** been run in a release build, where code shrinking could affect it.
* Street names did not appear on the MapLibre map in the emulator. The cause is unknown, so check on real phones. Markers no longer depend on the text and icon rendering that failed.
* New drivers show a 0.0 rating, and driver ratings are not calculated from passenger ratings.
* MapLibre adds native libraries, which makes the APKs much larger. Use the AAB for Google Play, so each phone downloads only what it needs.
* Refund webhooks and background payment checks are not implemented. A permanently failed refund keeps its money reserved. That, and captures with the wrong amount or currency, need an operator.
* The per-IP limit can affect people who share a network.
* Review the Razorpay SDK's permissions, startup code and library versions (`checkout` 1.6.41 with `standard-core` 1.7.23) as part of the professor's integration.
* CI (`.github/workflows/ci.yml`) is outside this upgrade's scope. It runs the backend and `:app` checks, but not the `:core` or `:driver` tests or the driver builds. Add them.
