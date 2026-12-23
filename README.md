# Light View

A gallery built on your phone, for memories kept in the cloud.

Light View indexes the photos and videos you keep in cloud storage and builds everything it shows on the phone: previews, the timeline, places, faces and search. Once indexed, your library works without a connection, and nothing about your photos goes to a server.

> **Status:** in active development. Usable day to day, but there are no releases yet and storage formats still change.

## Features

- **Offline library:** browse, search and open previews with no connection.
- **People:** faces found and grouped on the phone; you name and correct them.
- **Search** by place, date, camera, media type and person.
- **Favorites, an archive and a hidden folder** behind your screen lock.
- **Sync and backups** between your devices, end-to-end encrypted.
- **Gentle on data and battery,** with a daily data limit and charging rules.

Works with Google Drive folders, plain or encrypted with [rclone crypt](https://rclone.org/crypt/). Android 12 or later, arm64.

## Building

You need JDK 17, the Android SDK and Flutter (stable).

```
cd app
flutter build apk --debug
flutter install
```

Run `tools/check.sh` before committing; it runs every check that needs no device. See [docs/developer/setup.md](docs/developer/setup.md) for the development setup, and [docs](docs/README.md) for how Light View works.

## Contributing

Bug fixes and performance improvements are welcome; other contributions are paused for now. Read [CONTRIBUTING.md](CONTRIBUTING.md) first, and report security issues as described in [SECURITY.md](SECURITY.md).

## Licence

[GPL-3.0-or-later](LICENSE). People downloads its GPL-3.0 and MIT face models, and Photo search its Apache-2.0 image and text models; all run on the phone and none are bundled. Place names come from [GeoNames](https://www.geonames.org/) (CC BY 4.0).
