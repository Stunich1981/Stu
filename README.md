# Kilometa

Stuart's drive log (FleetCam Middleburg).

Start driving / End driving log with GPS and street address. Trips are saved on the phone; download the CSV each month.

Open: https://stunich1981.github.io/Stu/

## Android app

The same page also builds as an Android app (folder `app/`, Capacitor). The app keeps recording GPS with the screen locked and starts and ends drives by itself when the phone connects to or disconnects from the car's Bluetooth.

Every push to `main` that changes `index.html` or `app/` builds a new APK with GitHub Actions and publishes it as a release.

Download the latest app: https://github.com/Stunich1981/Stu/releases/latest/download/Kilometa.apk
