# Sync and backup

This page explains how Light View keeps the user's choices and kept data beyond one phone: the choice log both rely on, backup files, sync between devices through the storage service's app folder, and the keys that protect it. The byte formats are in [backup-file.md](../formats/backup-file.md) and [app-folder.md](../formats/app-folder.md).

Neither backups nor sync carry the catalog, which a walk rebuilds, or any credential. Both carry the same records, keyed by a file's `Fingerprint` (SHA-256 of its size and first 64 KiB of plaintext), never by a folder, account or device, so they still match after a file is moved, renamed or re-uploaded.

## The choice log

`ChoiceLog` is the only writer of `user.db`'s log. Every choice (a favourite, a library folder, a person's name) is an operation appended to a log and stamped by a hybrid logical clock. For each key the newest operation wins, so merging a log from a backup or another device is idempotent: reading a file twice or out of order changes nothing. Removals are operations too, so a missing file never means anything was deleted.

## Backup files

`BackupWriter` writes a ZIP at one of three `BackupLevel`s: `data` (choices and folders), `details` (plus each content's tag dump and thumbnail) or `complete` (plus each master preview). The higher levels let a new phone skip downloading originals. `BackupFile` is the engine's one entry to the file: the passphrase, writing, inspecting and restoring; `BackupMerger` restores, and `SyncItems` gives sync the same items. Android's `Backups` saves the file to the phone's Downloads folder.

A backup is encrypted by default with `BackupCipher`, a streaming AES-256-GCM format, so a backup of gigabytes needs one segment of memory, and a truncated or altered file reads as damaged rather than as a shorter backup. The passphrase is drawn by the app, never chosen by the user, so its strength is known. `BackupKeys` keeps two things apart: the derived key, readable in the background so scheduled work needs no prompt, and the passphrase itself, readable only shortly after the user unlocks the phone.

A restore merges; it never replaces. Each content's data is kept under the file its record names, so a file listed in the same place finds it with no read, and a moved file finds it by fingerprint once its first block is read. Data no file claimed after a complete walk of every folder is dropped; choices stay.

## Sync

Sync keeps one library's devices in step through the storage service's hidden app folder (Drive's `appDataFolder`). It is the only code that writes outside the phone, through `DriveAppData` with a token limited to that folder. Everything is sealed with the library's data key before upload, and file names are keyed hashes, so a listing reveals nothing. `Sync` composes the stages:

| Stage | Does |
|---|---|
| `Keys` (`Keys`) | joins or starts the library, takes the newest key epoch, publishes the user's key changes |
| `Choices` (`ChoiceSync`) | uploads this device's new operations in batches and merges every other device's |
| `Upload` (`ContentSync`) | uploads kept details and previews as packs, at the user's sync level (`EngineSettings.syncBackup`) |
| `FetchDetails`, `FetchPreviews` | takes other devices' packs by range reads, instead of downloading originals |
| `Copy` (`CopySync`) | writes a dated copy of this device's choices and items, then deletes what it replaces |

Each device is a **stream** (a random ID per install) and writes only its own stream's files. Its **device entry** records counters that only rise; `SyncStore` keeps each device's highest values, so an entry that goes backwards is reported as a rollback and never acted on.

Packs and copies cost bandwidth, so they wait for room within the daily data limit; choices, entries and epochs are small and never wait. A user action never talks to Drive: `Intents` records it on the phone in one transaction and asks for the stage that publishes it, so a crash or a lost connection never loses it.

**Ordering keeps every step safe to repeat.** A pack is checked against Drive's own checksum before its index names it. A copy is written, read back and listed in the device's entry before anything it replaces is deleted, and deletes go through a journal on the phone. A pack is deleted only by its writer, once no kept copy of any device lists its items: it is first marked condemned in the writer's entry and deleted a week later if still unused (`PackGc`), so no device is left counting on it. Nothing is deleted in a run that could not read every copy: absence is never evidence.

## Keys and devices

Whoever holds the library's **recovery key** (the backup passphrase) is a member. A new device joins with it; after that, each device keeps the data key under the Keystore and signs what it writes with a device key that never leaves the phone (`DeviceKeys`).

Keys move on in **epochs** (`Epoch.kt`): immutable files, named by their hash and signed by their author, each adding a data key boxed to every remaining member and wrapped under the recovery key. Removing a device or changing the recovery key publishes a new epoch, so a removed device reads nothing sealed afterwards and writes nothing the others accept. File names, tags and item IDs derive from the first key, so nothing is renamed or uploaded again when the key changes.

Two devices may publish epochs at once. `EpochTree` computes the same head on every device from the tree alone, whatever order the epochs arrive in; where branches remove each other's authors, the library is contested and nothing is written until the user gives a device the recovery key. An epoch of this device's that lost a fork is published again on the winner, so no removal or key change is lost.

## What stops sync

Failures are a `SyncProblem`. Most (Drive unreachable or full, a damaged file, a rollback) are reported and retried. Two stop every writer (`stopsWrites`): the key changed on another device and this one can't take it yet, or the library was deleted. `SyncStore.stop` keeps that stop, and each writer checks it. No sync problem stops browsing.

Deleting the user's sync data first writes an unsigned deletion mark (`Deletion`), which a user who lost the recovery key can still write. No device joins, writes to or puts back a marked library; a forged mark only stops sync, as deleting the files would.
