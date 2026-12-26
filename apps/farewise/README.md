# Farewise

Compares ways to travel between two places by total out-of-pocket cost and time: driving, train, coach,
London public transport, walking, cycling and flights. For driving it lists every charge you must pay
yourself (Dart Charge, Blackwall/Silvertown, Congestion Charge, ULEZ, Clean Air Zones, tolls), when to pay
and the penalty, then checks whether a detour or a different departure time is better value.

## Run
`node build.mjs` writes `dist/farewise.html`, one file that opens in any browser. Needs internet; no account.

## Android app
`android/` packs the same page into an installable app (Android 8 or later). It checks the download link twice a day and shows a notification and a bar when there is a newer build;
the release notes must keep the words `versionCode N`, which it reads.
GitHub builds it on every change. Once this is on the default branch, the newest build is always at
<https://github.com/KSVasanth104/KSVasanth104/releases/download/farewise-latest/Farewise.apk>.
Builds from other branches have a different signing key, so uninstall those before installing from the link.

## Test
- `node --test test/*.test.js` checks prices, hours, routes and ranking.
- `node build.mjs && node test/ui.mock.js` drives the page with canned replies (needs Playwright).

## Keep it correct
All prices, hours, deadlines and links are in `src/charges.js`. Update `CHECKED` when you re-check them.
Entries with `sure: false` were only confirmed by third parties, and the app says so.

## What is live and what is estimated
| | Source |
|---|---|
| Driving routes | Valhalla (FOSSGIS), OSRM as backup |
| Rush-hour delay | Estimated from time of day; live with an optional free TomTom key |
| Petrol and diesel | Live prices reported by about 8,000 UK stations (Fuel Finder, through the hourly `matthewgall/fuelfinder-archive`), middle price near the start. UK daily average as backup |
| Roadworks | London: TfL. Elsewhere: only with a TomTom key |
| Train and coach times | Transitous timetables; **fares are estimates** |
| London fares | TfL |
| Flights | **Estimated** fare and time by distance, with links to live prices. Type in the real fare to re-rank |
| Places | Photon, Nominatim as backup |

The public map services are free for light, non-commercial use. Move to paid or self-hosted ones before
sharing this widely. `src/geodata.js` holds airports (OurAirports, public domain) and outlines of London and the M6 Toll.
