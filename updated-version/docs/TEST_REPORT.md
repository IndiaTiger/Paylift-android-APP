# Test report

Run on 1 December 2026 (Windows 11, Node 24.14) on branch `feature/paylift-production-upgrade`. CI has not run.

| Check | Result |
|---|---|
| Backend: API, payments, rides, drivers, push, SOS, security | **91/91 passed** |
| Passenger app: unit, UI and end-to-end (`--rerun`) | **84/84 passed** |
| Shared module: push and map selection (`--rerun`) | **4/4 passed** |
| Driver app: UI, and driver with passenger through the real backend (`--rerun`) | **7/7 passed** |
| Skipped tests | **0** |
| Passenger screenshots (schematic map) | **Passed**; reference images unchanged |
| Lint | **0 errors.** Warnings: 51 (`:app`, debug and release each), 6 (`:core` debug), 0 (`:driver`) |
| Passenger debug, demo and release APKs and AAB; driver debug and release APKs and AAB | **Built**; ZIP integrity checked |
| Signatures | Debug and demo APKs valid (debug key). Release APKs are **unsigned** |
| Test gateway, demo engine, HTTP logging, emulator address or demo map URL in release files | **None found** |
| Secret scan (source, APKs and AABs) | **Clean** for known key formats. Git history not scanned |
| Published demo APK checksum | **Unchanged** |

## Emulator (Pixel 10 Pro XL), final debug builds, local backend
One passenger and one driver completed a trip on the same emulator:
1. The passenger topped up ₹500 (**simulated**), then picked both points by long-pressing the **real** map. The real road route was 1.7 km and the fare ₹103.01.
2. The driver, online through the app, received the offer with its route and markers, accepted it and arrived.
3. The passenger saw the arrival and PIN. The driver entered the PIN, then started and completed the trip.
4. The passenger's balance went from ₹500 to ₹396.99 (shown as ₹397). The driver's share was ₹83.39.
5. SOS with no emergency contact set said that nobody was texted and that emergency services had not been contacted.

There were no PayLift crashes in the final trip. The emulator was slow, so this backend used `OFFER_TIMEOUT_SEC=180` and `PILOT_LOCATION_MAX_AGE_SEC=600` instead of 30 and 120. The test was interrupted by script errors and a computer sleep, and the same trip was continued afterwards.

The demo build, and release builds signed with a debug key, also opened to sign-in without crashing. **This was before the final marker fix**; the final demo and release files were built but not run.

**Bugs found on the emulator and fixed:** map markers did not appear, and the first fix crashed the passenger app when its map opened. **Still open:** street names do not appear on the emulator's map.

## Real external services used
Photon (search and place names), OSRM (routes) and OpenFreeMap (map tiles).

## Not tested
* Twilio, Firebase, Google and Razorpay with real accounts. No Twilio test credentials were available, and Twilio's test credentials do not work with Verify.
* Push notifications on a device, delivered SOS texts, and the map in a release build.
* Physical phones, instrumented (`androidTest`) tests, load, penetration and manual accessibility testing, and production deployment.

## Changes to existing tests
No tests were removed or skipped.
* Production secrets in one test are now 32 characters, because short ones are rejected.
* The provider test expected FCM to be unsupported. It now expects FCM to require its credentials file.
* The passenger test setup now records the SOS location. Its existing checks are unchanged.
