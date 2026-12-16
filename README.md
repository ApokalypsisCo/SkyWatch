# SkyWatch

An ATAK-CIV plugin that shows live aircraft on the ATAK map and warns you when they matter.

- Real-time ADS-B from an RTL-SDR dongle, a network receiver (Beast, AVR, SBS, JSON, GDL90) or free online feeds. No API keys.
- Offline aircraft database with type photos and capability notes.
- Watch list by tail number, hex, type or callsign.
- Geofence rings with their own vibration patterns, plus approach and countdown alerts.
- Follows aircraft beyond your detection range, and an offline manual inside the plugin.

## Install

Download the signed build for your ATAK version from the [Releases](https://github.com/ApokalypsisCo/SkyWatch/releases) page and install it. Uninstall any older SkyWatch first. A plugin only loads in the ATAK version it was built for.

Then open SkyWatch from the ATAK toolbar. The Manual tab explains everything.

## Privacy

A local receiver sends nothing off the phone. Online tracking, route lookup, the database download and the update check each contact a third-party service, and each asks for your consent first.

## Licence and notices

SkyWatch is free software under the GNU General Public License, version 2 or later (see `LICENSE` and `NOTICE`). It includes librtlsdr and libusb. The type photos have their own licences, listed in the plugin.

This repository is here so the source is available. Official signed builds are published only on the Releases page. Please don't submit builds of this project to TAK.gov or elsewhere under the SkyWatch name or as your own work; if you modify it, please give it a different name and icon.

SkyWatch is not for navigation or flight safety, and is not affiliated with or endorsed by TAK.gov, the TAK Product Center, adsb.fi, adsb.lol or adsbdb.com.

Developer notes (building, settings, add-on interface) are in [docs/DEVELOPERS.md](docs/DEVELOPERS.md).
