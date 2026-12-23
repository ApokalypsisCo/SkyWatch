# SkyWatch 1.44: developer notes

Live aircraft on the ATAK map from free online feeds and/or a local ADS-B receiver, with an offline
aircraft database, watchlist, per-category map symbols, geofence rings with their own vibration
patterns, and approach warnings.

## Install
1. Submit the pipeline source zip to the TAK.gov third-party pipeline. Use the zip that matches your
   ATAK version (ATAK_VERSION in app/build.gradle).
2. Uninstall any older build, install the signed APK, load it in ATAK's Plugins manager.
3. Tap the SkyWatch toolbar button. The first start unpacks the database (allow a minute).

## First setup
- Zones tab: choose the centre (my position, map centre, pinned point) and edit the rings.
- Setup > Aircraft types: map symbol (friendly / hostile / neutral / unknown) and alerts for each category. "Look up a type" (the type reference) is on the Watch tab.
- Watch tab: tail numbers, hex addresses, type codes, callsign prefixes, operator text.
- Setup tab: data sources.

Defaults: online feeds off until you agree to the warning (other receivers: Setup, Receiver); rings 2 / 5 / 10 nm; airline and general aviation do not raise ring or
approach alerts; Military and Fire = friendly, Law, Government, Drone = unknown.

## USB dongle (no driver app)
Choose Setup, Receiver, USB dongle. Plug an RTL-SDR dongle into the phone (OTG adapter), antenna attached,
and allow the USB prompt. Works with RTL2832U dongles including FlightAware Pro Stick / Pro Stick Plus,
Nooelec NESDR, RTL-SDR Blog V3 and V4 and the other IDs in usb/RtlIds.java (R820T/R820T2/R828D, E4000,
FC0012/13, FC2580 tuners). 1090 MHz only. The driver is librtlsdr and libusb built into the plugin
(app/src/main/cpp). If the plugin has no native library for your phone, SkyWatch says so and the
"RTL-SDR (driver app)" receiver still works.

## Keeping reception running
SkyWatch holds a CPU wake lock while receiving (switch under Setup), the first time you open SkyWatch it offers to open ATAK's Android settings page, where Battery can be set to
Unrestricted (the system's one-tap dialog only works for an app's own package, not for ATAK), and restarts a dongle that stalls or is unplugged. Setup shows how Android last ended ATAK
(Android 11 and later) and whether the last SkyWatch session ended unexpectedly, which tells you whether the cause
was memory, a battery manager, a crash or heat. The permissions are WAKE_LOCK and
REQUEST_IGNORE_BATTERY_OPTIMIZATIONS; what actually applies is what ATAK itself holds, and SkyWatch reports
if Android refuses.

## Approach details and following
Approach lines show the time until the aircraft is inside the approach area and its distance from it (always, only
when zoomed in, or off: Setup, Display; the lasting-line time and following settings are on the Zones tab). An aircraft you follow from its detail screen, or that raised an approach
alert (Zones tab can turn this off), stays on the map after leaving the search range, up to a set distance beyond it or to
its destination when route lookup knows it. Online tracking asks the feed for these aircraft in one extra request per
poll, so it counts against the request limit. You are notified when the signal is lost or following ends. A receiver
cannot follow beyond its own range. GDL90 emergency codes raise the same emergency alerts as squawks 7500, 7600, 7700.

## Manual and updates
The Manual tab holds an offline, text-only manual (assets/manual.txt). Setup > About and updates has Check for updates, which reads
`version.json` from https://github.com/ApokalypsisCo/SkyWatch (raw.githubusercontent.com, main branch) after a consent warning and only tells you whether
a newer version exists. The Database download has its own consent warning. Keep version.json at the repository root:
`{"version":"1.23","notes":"short text","url":"https://github.com/ApokalypsisCo/SkyWatch/releases"}`.

## Add-on interface (stand-off distances)
SkyWatch itself knows nothing about weapons. Another ATAK plugin can report an extra reach, in metres, for any aircraft, and
SkyWatch will use it for alerts when Zones > Stand-off add-on > "Alerts use" is set to the stand-off distance (default: the
aircraft itself). Messages are local ATAK broadcasts sent with `AtakBroadcast.getInstance().sendBroadcast(intent)`.

Add-on to SkyWatch, action `com.skywatch.atak.STANDOFF` (all extras optional; a message with no extras just says hello):
- `String[] icao`: six-digit hex addresses
- `double[] radius_m`: reach per aircraft in metres; 0 removes the entry; values are capped at 2000 km
- `String[] label`: short text such as "AGM-114 8 km" (shown on the aircraft's detail screen and in alerts' stand-off note)

Entries expire after 30 seconds unless sent again, so nothing stays if the add-on stops. While an add-on has sent a message
within the last minute, SkyWatch broadcasts the aircraft list about once a second.

SkyWatch to add-on, action `com.skywatch.atak.AIRCRAFT`: `int count` and parallel arrays `String[] hex, type, category,
callsign` and `double[] lat, lon, alt_ft, track, speed_kt` (NaN where unknown), at most 400 aircraft.

An aircraft with reach counts as inside a ring, or the approach area, when its reach touches it, and the approach
prediction and countdown use the same enlarged radius. Without an add-on nothing changes.

## Receiver tab, history, notes and recordings (1.32)
- Layout: tabs are Aircraft, Alerts, Watch, Zones, Receiver, Setup, Manual. The type table moved into Setup (section "Aircraft types"). Sections open and close by tapping a heading (Panel.collapseSections).
- `Receiver.java` holds range plot, terrain check, health numbers, saved alert history, notes, recording/replay and export/sharing. Files are in `atak/tools/skywatch/`: `rangeplot.txt`, `notes.json`, `history.csv`, `recordings/`, `export/`, `import/`.
- Range plot (`core/RangePlot`): farthest contact per 10 degree sector and altitude band, only from own receivers (sources `SDR`, `receiver`, `GDL90`); online feeds and `replay` are ignored. `core/PlotShapes` turns it into polygons (heard, no data, suspect, terrain limit) that `MapLayer.overlay` draws.
- Terrain check (`core/Radio`): 4/3-earth radio horizon plus terrain blocking along each sector's centre bearing, sampled from ATAK's `ElevationManager`; unknown ground counts as sea level; calculated on a background thread when the position or antenna height changes.
- Quiet hours (`core/Quiet`): Engine splits events into silent and loud (emergencies stay loud unless switched off). Ring cooldown: `Config.Ring.cooldownSec` replaces the fixed 60 s re-entry time.
- Recording: `core/Recording` CSV lines (one per aircraft about every 3 s, 25 MB cap) with replay through `Store` under source `replay`; live sources stop during a replay (`Engine.stopLive`) and restart when it ends. KML conversion is in `Recording.kml`.
- Watchlist sharing (`core/WatchShare`): JSON file `{"skywatch":"watchlist","entries":[...]}`; ATAK's send dialog is used for sending.

## Licensing
SkyWatch is GPL-2.0-or-later because it links GPL code (librtlsdr). See LICENSE, NOTICE and licenses/.
Anyone you give the plugin APK to is entitled to this source.

## Online use
Turning on online tracking or route lookup, downloading the database and checking for updates each show a warning that must be agreed to. Muting, clearing alerts
and switching notifications off ask for confirmation.
Limits: adsb.fi 1 request per second, personal non-commercial use. adsb.lol 500 requests per day per IP
without a key. Suggested poll time 5 s (adsb.fi / Auto) or 60 s (adsb.lol, about 8 hours a day).

## Approach lines
After an approach alert the line stays, labelled with the aircraft and alert time: red while still predicted,
orange afterwards (last predicted line, not a current forecast). It is removed 10 minutes after the prediction
ends (Setup, Display; 0 keeps lines only while predicted) or with "Clear approach lines" on the Alerts tab.

Approach predictions use the track and speed the aircraft reports. A turn is taken from
the aircraft's recent track change (the first 45 seconds only). The autopilot's selected heading is used only when the feed shows the
autopilot engaged without LNAV or approach mode (online and JSON feeds); otherwise it can be any number.
A route-based alert (online route lookup) is raised only when the aircraft is flying within 45 degrees of its destination and
that course passes the approach zone; its line runs from the aircraft towards the destination as far as the zone.

## Show on map
"Show on map" on an aircraft's detail screen pans to it and draws two steady rings (cyan and yellow) around it for a minute, or until you tap Clear highlight or empty map. The rings stay the same size on screen at any zoom (Setup > Display > Highlight ring size changes that size), so the aircraft stands out in busy airspace.

## Lost aircraft
When an aircraft stops being received (it leaves the list after the usual 60 s or longer when online polling is slow), SkyWatch can keep its marker on the map, drawn grey and titled "LOST hh:mm", at the last reported position. Setup > Display > Show lost aircraft chooses which aircraft qualify (off, watched, approach alerts, both, all shown; default both) and Keep lost aircraft sets how long (5 min to 4 h, or until cleared; default 30 min). The aircraft keeps all its details, is listed in grey after the live aircraft, and is removed when it is received again. Lost aircraft never raise alerts and are not sent to add-ons. The grey tint uses the marker colour setting of ATAK; if a device shows the symbol in its normal colour, report it.

## Trails
The Trails button cycles through all aircraft, watched / approaching / tapped only, and off. Tapping an aircraft
marker on the map gives it a trail until you tap another marker or empty map. A trail
starts from when SkyWatch first receives the aircraft and grows as it moves.

## Type pictures (offline)
Pictures show in aircraft details and in the type reference. This build includes one for each of the 152 types in the
reference table, with author, license and source in assets/photos/credits.tsv (Wikimedia Commons).
* Build them in (needs Python 3 and internet on a computer): `python tools/fetch_type_photos.py`.
  Check photo-review.html, fix mistakes in tools/photo-overrides.txt, run again, then submit the
  `-photos-pipeline-source.zip` it writes. Pictures and credits come from Wikimedia Commons.
* Or copy your own to atak/tools/skywatch/photos/ on the phone, named by type code (C130.jpg, H60.png).
  Optional credits.tsv there: code, author, license, source page, separated by tabs.

## Phone notifications
Alerts are also posted to Android's notification shade through ATAK, silently; vibration and tone come
from SkyWatch's own patterns. Tapping one opens ATAK. Switch them under Alerts. ATAK's notifications
must be allowed in Android settings.

By default alert vibration and tones follow the phone's do-not-disturb mode ("Respect do-not-disturb" under
Alerts, on by default). Turning it off, after a confirmation, makes alerts use the alarm channel so they
vibrate and sound through do-not-disturb.

## Map visibility
SkyWatch aircraft, rings and trails stay on the map even when ATAK's Overlay Manager has the matching
marker category switched off. To hide them, use Setup > Aircraft types > Show, the ring and trail switches under Setup,
or turn tracking off. The Ring opacity slider under Setup > Display sets how see-through all rings are.

## Receivers
| Choice | What it needs |
|---|---|
| RTL-SDR | The "Rtl-sdr driver" app (marto.rtl_tcp_andro). Press Start driver. Decoding runs in the plugin. Can also point at an rtl_tcp server elsewhere by changing the host after selecting RTL-SDR. |
| GDL90 | Stratux, Sentry or similar sending UDP to port 4000 |
| Beast / AVR / SBS | dump1090 or readsb TCP output (30005 / 30002 / 30003) |
| JSON | http address of a readsb / tar1090 aircraft.json |

## Offline data
- Bundled: about 650,000 aircraft (tar1090-db merged with plane-alert-db), dated early December 2026.
- Update: Setup > Download update, or put aircraft.csv.gz (and optionally plane-alert-db.csv) in
  atak/tools/skywatch/import and press Import files.
- Type reference: 150-odd types. Figures are approximate and were not checked against manufacturer
  sources. Add or correct them in atak/tools/skywatch/types.psv (same format as app/src/main/assets/types.psv),
  then restart ATAK.

## Limits
- ADS-B only shows aircraft that transmit and are heard. Some military and police flights do neither,
  and without multilateration a lone dongle gives no position for Mode S only aircraft.
- Filed flight plans are not broadcast. Approach warnings use track, turn rate and autopilot heading,
  plus the scheduled destination for airline callsigns if route lookup is on.
- Switching the receiver between 1090 MHz and 978 MHz (US UAT) is not supported: 1090 MHz only
  (GDL90 receivers deliver whatever they receive).
- adsb.fi: personal, non-commercial use, https://adsb.fi . adsb.lol: ODbL, https://adsb.lol .
- Not for navigation or flight safety.

## Data credits
tar1090-db (wiedehopf; database maintained by Mictronics). plane-alert-db (c) SDR-Enthusiasts and
contributors, Open Database License 1.0.


## Watch list file format

A watch list import file (`.json`, up to 3 MB, up to 2,000 entries) looks like this. `folders`, `folder` and `note` are optional, and files without them (older versions) import as before.

```json
{
  "skywatch": "watchlist",
  "folders": [ { "name": "Rendition", "aff": "h" } ],
  "entries": [
    { "kind": "TAIL", "value": "N1HC", "aff": "", "detect": true, "folder": "Rendition", "note": "rendition, Gulfstream IV" }
  ]
}
```

- `kind`: `TAIL`, `HEX`, `TYPE`, `CALLSIGN` (starts with) or `OPERATOR` (operator or tag contains). `value` is upper-cased on import.
- `aff`: `f`, `h`, `n`, `u`, or empty to use the folder's symbol, then the category's.
- `folder` names a folder; it is made if not listed in `folders`. A folder's `aff` is its symbol. Alerts-off is never imported.
- `note` is up to 500 characters. Names are limited to 40 characters.
- Import with Watch > Import...: Add and update (new entries are added; an entry with the same `kind` and `value` takes the incoming `note`, `folder`, `aff` and `detect` when they are not blank) or Add new only. Nothing is deleted. Entries that cannot be used (unknown `kind`, empty or over-long `value`, more than 2,000) are skipped and counted. The same JSON, as `watchlist.json`, is what a share package holds.

### Prompt for building a list with an LLM

Copy everything between the lines into the LLM, then add a description of the aircraft you want (and, if you like, how to group them).

---
You are making a watch list file for SkyWatch, an Android plugin for ATAK. Output ONLY one JSON object, no explanation and no code fence, in exactly this shape:

{"skywatch":"watchlist","folders":[{"name":"FOLDER NAME","aff":""}],"entries":[{"kind":"TAIL","value":"N12345","aff":"","detect":true,"folder":"FOLDER NAME","note":"short details"}]}

Rules:
- "skywatch" must be the text watchlist. "entries" is a list of up to 2000 entries.
- "kind" must be one of: TAIL (registration, such as N12345 or G-ABCD; one registration per entry), HEX (ICAO hex address, exactly 6 hex digits, such as A1B2C3), TYPE (ICAO type code, such as B738 or GLF4), CALLSIGN (callsign prefix, such as RCH), OPERATOR (text that appears in the owner or operator name in the database, such as OHIO DEPT OF PUBLIC SAFETY; matched as written, so use the wording the database uses).
- "value" is text, upper case, at most 60 characters. Never invent a registration, hex address or type. If you are not sure of a value, leave that aircraft out and say nothing about it inside the JSON.
- If one aircraft has several registrations, make one TAIL entry for each and say so in each note.
- "aff" is "" (use the folder's or the category's symbol) or one of "f" (friendly), "h" (hostile), "n" (neutral), "u" (unknown).
- "detect" is true to alert when the aircraft is detected, otherwise false.
- "note" is optional, up to 500 characters: who uses the aircraft, why it is watched, and words someone might search for. Leave it out if there is nothing to say.
- "folder" is optional, up to 40 characters. Every folder you name must also be in the "folders" list, which holds objects with "name" and "aff" ("" or f, h, n, u). Use no folder for entries that need none.
- Use plain double quotes and valid JSON: no comments, no trailing commas.
---

Save the reply as a file ending in `.json`, put it on the phone, and open Watch > Import... > Browse for a file. SkyWatch reports how many entries it added, updated and skipped (and why); fix the skipped ones and import again.
