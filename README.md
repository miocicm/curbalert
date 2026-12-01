# CurbAlert

Personal Android app for NYC street parking (starting with Queens).

- Pin where you parked (long-press the map, or GPS).
- Tap the car: street cleaning schedule for that block, plus nearby construction closures, permitted street events and film permits.
- Background check every ~2 hours: a reminder the evening before street cleaning, and an alert for any new closure/permit within your chosen radius.

**Install:** on your phone open
https://github.com/miocicm/curbalert/releases/latest/download/CurbAlert.apk

Every push to `main` builds a new APK via GitHub Actions and replaces that download.

Data: NYC Open Data (parking signs `nfid-uabd`, closures `i6b5-j7bu` / `478a-yykk`, events `tvpp-9vvx`, film `tg4x-b46p`) and NYC DOT's ASP holiday calendar. Snow-day ASP suspensions aren't included. Always read posted signs.
