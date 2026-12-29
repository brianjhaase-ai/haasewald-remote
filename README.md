# Haasewald Remote

An Android remote for the LG C4 TV and the Sony UBP-X700, over home Wi-Fi.

- **Updates:** every push to `main` that changes the app is built, signed and published as a Release. The app's Update button installs it and keeps saved devices.
- **Never replace `signing/release.p12` or its password.** Android only accepts updates signed with the same key. The key file is encrypted; its password is the `SIGNING_PASSWORD` repository secret and must never be committed.
- **Adding a device type:** write a `Driver` (see `core/Driver.java`), register it in `Drivers.java`, detect it in `Discovery.java`, and add its buttons to `LAYOUTS` in `assets/app.js`. Add a pretend device in `test/pretend.js`.
- **Tests:** `cd test && npm ci && node run.js` (needs Java 17+ and Node).
- **Next release:** PowerView blinds, Harbor Breeze fan.
