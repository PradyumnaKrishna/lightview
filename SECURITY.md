# Security policy

## Reporting a vulnerability

Please report security issues privately, through GitHub's **Report a vulnerability** button on this repository. Do not open a public issue. Include the steps to reproduce and the version or commit affected.

## What is in scope

- **Changes to the user's library.** Any path by which the app could modify, upload, rename or delete the user's files, other than Android's own dialogs for its trash, which the user answers for the phone's own photos. The token used for the library has read-only scope; the app's own data lives in the storage service's hidden app folder, under a separate token.
- **Synced and backed-up data.** What Light View keeps in the app folder is sealed with the library's key, which only the user's recovery key unlocks. Each device signs what it writes, and removing a device or changing the recovery key rotates the library's key. Ways for someone holding the app-folder token, or a removed device, to read, forge or silently roll back that data are in scope.
- **Decrypted data leaving the phone.** The catalog, thumbnails and previews hold decrypted names and images. They are excluded from Android backups and device transfer; exports happen only when the user asks.
- **Secrets on the phone:** the rclone crypt passwords, the Google client's secret, sign-in tokens and the recovery key, kept under the Android Keystore.

## Out of scope

- Vulnerabilities in rclone, ONNX Runtime, LiteRT or Android itself; please report those upstream.
- Test fixtures and the fake storage server, which hold only generated data and random test credentials.
