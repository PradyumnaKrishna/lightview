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
- **Gentle on data and battery,** with charging rules and an optional daily data limit.

Works with Google Drive folders, plain or encrypted with [rclone crypt](https://rclone.org/crypt/). Android 12 or later, arm64.

## Connecting Google Drive

Light View signs in through a Google Cloud client of your own, so your photos go through no one else's project. Set it up once, in **Settings › Google client**, which links to each page:

1. Create a project and turn on the Google Drive API.
2. Fill in the consent screen, then create an OAuth client of type **Desktop app**.
3. Publish the app under **Audience**. Left in Testing, Google ends access after 7 days.
4. Import the client's JSON file, or paste its ID and secret, then sign in. Google warns that the app isn't verified: it is your own project.

Signing in asks for read-only access. If you used Light View before 0.9.5, your folders stay and wait for you to do this.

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
