# CurbAlert — Pending features

Not built yet. Parked until testing of the current version is done.

## Next up

### 1. Meter parking reminder
- When a spot is saved (auto-detect or manually) on a **metered block**, send a notification:
  "🅿️ You parked at a meter — $X/hr until 7 PM" with quick buttons **1 hr / 2 hr / Enter time**.
- Remind ~10 min before expiry and at expiry. Skip when meters aren't in effect (Sundays, after hours).
- Data: meter-related signs are already in the parking sign data we load; NYC DOT also publishes meter rates by block face.
- Note: exact-to-the-minute alarms need a one-time "Alarms & reminders" permission; reminders within a couple of minutes work without it.
- Overlap: if paying with the ParkNYC app, it already has expiry alerts — this is mainly for paying at the physical meter.
- Cost: $0. Estimate: ~1 day.

### 2. Scan meter receipt → expiry time
- "Scan receipt" button: take a photo, read the expiry time with Google ML Kit text recognition (free, on-device, ~260 KB), show it to confirm/fix, then set the reminder from #1.
- Thermal receipts can be faded/curled, so the confirm step is required. Need a few photos of real NYC meter receipts to tune it.
- Possible extension: scan a parking *ticket* (summons) to log violation, date, amount and payment deadline.
- Cost: $0. Estimate: ~1 day after #1.

## Ideas to make it stand out

### Driving / parking achievements (gaming-style)
- Unlockable badges with a pop-up when earned, plus an achievements screen showing locked and unlocked ones.
- Example ideas (to refine): moved the car before street cleaning X times in a row, a month with no tickets, first spot saved, parked in all five boroughs, auto-detect used 100 times.
- Everything is tracked on the phone; no account or server needed. Cost: $0.

### Map skins
- Let the user pick a map look in settings (e.g. light, dark/night, high-contrast, retro).
- The app uses osmdroid, so skins can be done with color filters on the existing map (free, on-device) or by switching to other tile providers (check each one's free-use limits).
- Cost: $0 with color filters.

## Later / when needed
- **iPhone (iOS) version — revisit at release:** native rewrite in Swift (the data/rules logic ports over; UI and phone-specific parts are new).
  - Build: needs macOS/Xcode — GitHub Actions macOS runners can do it (fewer free minutes on private repos).
  - Install: no APK-style sideloading. Free Apple ID = reinstall every 7 days; Apple Developer account (~$99/yr) for TestFlight/App Store.
  - Auto-detect: iOS limits background Bluetooth car detection; likely switch to motion-based "drive ended" detection (Core Motion).
  - Notifications: scheduled local alerts work fine on iOS.
  - Option: move data/rules logic to Kotlin Multiplatform beforehand so both apps share it.
- **Other boroughs:** flip on Manhattan, Brooklyn, Bronx, Staten Island (code already supports it; needs testing on each).
- **Long Island:** would need different data sources (NYC Open Data only covers the five boroughs).
- **Map tiles at scale:** if the app gets many users (thousands), switch from OpenStreetMap's free tile servers to a paid provider (~$20–80/month) to comply with OSM's tile usage policy.
- **NYC Open Data app token:** optional; add a `SOCRATA_APP_TOKEN` repository secret and the next build uses it.
- **Film permits:** the city's Film Permits dataset hasn't updated since late Aug 2026; the app picks it back up automatically if the city resumes.
- **Snow-day ASP suspensions:** not included (announced at short notice); would need the NYC 311 API (free key).
