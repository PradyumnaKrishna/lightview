# Backup file format

This page specifies the backup file: its levels, entries, JSON documents, encryption envelope and version rules. For
what sync keeps in the storage service, see [App folder format](app-folder.md); for the design, see [Sync and
backup](../architecture/sync-and-backup.md). The code is in `engine/core/.../backup/file/` and `data/choices/`. A backup holds no
catalog, no thumbnail that can be rebuilt, no per-device setting, no rclone config and no credential.

## Fingerprint

Records are keyed by a content's fingerprint (`data/identity/Fingerprint.kt`): SHA-256 of the file's size as an 8-byte big-endian
integer followed by its first `min(size, 65536)` bytes of plaintext (decrypted, for rclone crypt), as 64 lower-case hex.

## Levels

| Level | Holds |
|---|---|
| `data` | the user's choices and the library's folders |
| `details` | `data`, plus each content's tag dump and thumbnail |
| `complete` | `details`, plus each content's preview (1440 px long edge, `Previews.MASTER_LONG_EDGE`), and a thumbnail only for content without one |

## Container

A ZIP archive (ZIP64 allowed), plain or inside the [encryption envelope](#encryption-envelope). Entries, in this order
(`BackupWriter`, in `BackupFile.kt`):

| Entry | Levels | Content |
|---|---|---|
| `manifest.json` | all | first entry, at most 64 KiB |
| `choices.json` | all | second entry |
| `content/<fingerprint>/record.json` | details, complete | the content's record |
| `content/<fingerprint>/tags.gz` | details, complete | the tag dump (stored) |
| `content/<fingerprint>/thumbnail.webp` | details | when the record has `thumbnail` (stored) |
| `content/<fingerprint>/preview.webp` | complete | when the record's `preview` has a size (stored) |

A content's entries are contiguous and start with its record. A reader:
- refuses a file whose first entry isn't `manifest.json` (not a backup) or whose second isn't `choices.json`
  (incomplete);
- ignores entries outside `content/`, unknown entries, a content's entries that don't follow its record, and a record
  whose `fingerprint` isn't its directory's. Older files also hold `header.bin` and a record's `header.blocks`, the
  header blocks then kept; readers ignore both;
- reads entries by name and extracts nothing to a path.

## manifest.json

```json
{"format": "lightview-backup", "version": 3, "readVersion": 3,
 "id": "<random UUID>", "createdAt": "<RFC 3339, UTC>",
 "writer": {"app": "Light View", "version": "<app version>", "device": "<device model>"},
 "level": "complete",
 "folders": [{"source": "drive", "crypt": true, "id": "<folder ID>", "name": "Photos"}],
 "counts": {"ops": 120, "contents": 1500, "thumbnails": 0, "previews": 1480},
 "bytes": 410000000}
```

`writer`, `counts` and `bytes` (an uncompressed estimate) are for display only. In `folders`, `source` is the backend
(`drive` today), `crypt` whether the folder is read through rclone crypt, and `id` the folder's ID there. An unknown
`level` is damage.

## record.json

| Field | Meaning |
|---|---|
| `fingerprint`, `size` | required |
| `file` | `source`, `id`, `name`, `folder`, `modifiedAt` (epoch ms): where the writer last listed it; a hint, never identity. A restore keeps the data under the content key `<id>\|<size>\|<modifiedAt>` |
| `tags` | `extractor`: the dump's `TagReader.EXTRACTOR_VERSION`; `error`: why extraction failed, or null |
| `thumbnail` | how the carried thumbnail was made (`tier`: `master` from the preview, `embedded` from the file's own; `version`) |
| `preview` | `version`, `decoder`, `width`, `height`; or `failure` and no size when none could be made. Failures are carried at every level |
| `ignored` | stages whose problems the user ignored for this content: `metadata`, `master`, `analysis` |

Every field except `fingerprint` and `size` is optional. Unknown fields are ignored.

The **tag dump** (`media/tags/RawTags.kt`) is gzip of UTF-8 lines `key<TAB>value<LF>`, with backslash, tab, LF and CR
escaped as `\\`, `\t`, `\n`, `\r`. Values are library-neutral text (ISO 8601 instants, rationals as `n/d`).

## choices.json

The user's choices as an operation log (`backup/file/ChoiceLogFile.kt`, `data/choices/LoggedOp.kt`, `data/choices/ChoiceLog.kt`):

```json
{"format": "lightview-choices", "version": 6, "readVersion": 6,
 "ops": [{"id": "<UUID>", "at": 1761559200000, "n": 0, "origin": "<install>",
          "subject": "<fingerprint>", "field": "favorite", "item": "", "value": "1"}]}
```

`at` and `n` are a hybrid logical clock (epoch ms, a counter). For each `(subject, field, item)` the largest
`(at, n, id)` wins. `value` is a string or null. `item` is empty unless the table gives it.

| Fields | `subject` | `item` | `value` |
|---|---|---|---|
| `favorite`, `archived`, `hidden` | fingerprint | | `1` / `0` |
| `folder` | folder key | | kind (`drive`, `drive-crypt`), or null once removed |
| `folderName`; `cryptCheck` | folder key | | 1–100 characters; 32 hex, or null |
| `account`; `crypt` | folder key | | the Google account's email; 64 hex, the hash of an rclone crypt section |
| `excluded` | folder key | ID of a folder inside | `1` / `0` |
| `movedTo` | folder key | | folder key of its new place |
| `person`, `personHidden` | person ID | | `1` / `0` |
| `personName`; `personCover` | person ID | | 1–100 characters, or null; face key, or null |
| `personFace` | person ID | face key | `1` (is), `0` (is not), null (no choice) |
| `mergedInto` | person ID | | person ID, or null |
| `faceIgnored` | fingerprint | face box | `1` / `0` |

- Files from builds up to 0.7.0 may hold albums' fields, `album`, `item`, `name` and `cover`; readers drop them, and
  no field reuses their names.
- Person IDs are UUIDs. A **folder key** is `<backend>:<folder ID>`, the same plain or through crypt.
- A **face box** is `x0,y0,x1,y1` in thousandths of the upright photo (`0 <= x0 < x1 <= 1000`, likewise y). A **face
  key** is `<fingerprint>:<box>`. Boxes match a detector's faces by overlap.
- `cryptCheck` (`source/crypt/ConfigCheck.kt`): the first 16 bytes, hex, of HMAC-SHA256 keyed by rclone's data key ‖ name key ‖
  name tweak, over `lightview-crypt-check`, the folder ID, name mode, name encoding, whether directory names are
  encrypted, and the suffix, joined by 0x00. An unencrypted backup leaves every
  `cryptCheck`, `account` and `crypt` out.

A reader keeps an operation on an unknown `field` in its log, unfolded, and writes it back in what it exports and syncs.
It refolds the whole log when `ChoiceLog.FOLD_VERSION` rises. It skips and counts a malformed operation on a known field,
and holds back one dated more than a day past its clock. Operations with origin `local` are never exported.

## Encryption envelope

An encrypted file starts with `LVBACKUP`; anything else is read as a plain ZIP (`BackupCipher`). Layout:

`LVBACKUP` ‖ envelope version `1` ‖ scrypt log2 N `16` ‖ scrypt salt (16) ‖ file salt (32) ‖ nonce prefix (7) ‖ check
(16) ‖ body

- **Passphrase** (`Passphrase`): 24 characters of Crockford's base32, drawn by the app. On entry, case, spaces and
  dashes are ignored, and `O`, `I`, `L` read as `0`, `1`, `1`. It is also sync's recovery key.
- **Passphrase key** (`BackupKey`): scrypt of the upper-case ASCII text with the 16-byte salt, N = 2^16, r = 8, p = 1,
  32 bytes. Any other `logN` is damage.
- **File key**: HKDF-SHA256 (salt: the file salt; input: the passphrase key; info: `lightview-backup v1` ‖ the 65 header
  bytes before the check). **Check**: the same HKDF with info `lightview-backup v1 check`, first 16 bytes; a mismatch
  means a wrong passphrase.
- **Body**: the ZIP in 1 MiB plaintext segments, each AES-256-GCM with a 16-byte tag and nonce = prefix ‖ segment number
  (4 bytes, big-endian) ‖ last-segment flag (1 byte): the STREAM construction, as in Tink's streaming AEAD. A last
  segment is always written, even when empty.

## Versions

Each JSON document carries `format`, `version` (the format the writer followed) and `readVersion` (the lowest version a
reader must implement to read it; absent means `version`). A reader at version `current` that reads back to `oldest`
(`backup/DocumentVersion.kt`) refuses a document as **newer** when `readVersion > current` (the user is told to update) and
as **older** when `version < oldest`; otherwise it reads it, ignoring unknown fields.

| Document | Writes | Reads |
|---|---|---|
| `manifest.json` and its records | 3 | 2–3 |
| `choices.json` | 6 | 4–6 |
| encryption envelope | 1 | 1 |

A field's meaning never changes in place, and a removed name is never reused. A change older readers can't read
correctly raises both numbers. A change they can ignore, such as a new optional field or entry, raises `version` only.
Readers already skip, with no bump, a new choice `field` (kept unfolded) and new ZIP entries or record fields.
