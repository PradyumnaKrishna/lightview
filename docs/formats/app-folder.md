# App folder format

This page specifies the files sync keeps in the storage service's hidden app folder. For the backup file, see [Backup
file format](backup-file.md); for the design, see [Sync and backup](../architecture/sync-and-backup.md). The code is in
`engine/core/.../sync/`. On Drive the folder is `appDataFolder`, reached with a token of its own that has only the
`drive.appdata` scope (`DriveAppData`).

## Files

| Drive name | Kind | Sealed | `t` | `s` |
|---|---|---|---|---|
| `nameOf("dev/<stream>")` | device entry, rewritten in place | yes | `dev` | yes |
| `nameOf("ops/<stream>/<seq>")` | choice batch | yes | `ops` | yes |
| `nameOf("pack/<stream>/<n>")` | pack | each item | `pack` | no |
| `nameOf("idx/<stream>/<n>")` | pack index | yes | `idx` | yes |
| `nameOf("copy/<stream>/<seq>")` | dated copy | yes | `copy` | yes |
| `epoch-<id>` | key epoch | no, signed inside | – | – |
| `epoch-<epoch id>-<nameOf("card/<stream>/<epoch id>")>` | card | yes | – | yes |
| `deleted-<library ID>` | deletion mark | no | – | – |

A **stream** is a random UUID naming one install. A device writes only its own stream's files. The quoted string is the
file's **logical name**, sealed inside the file. `t` and `s` are Drive app properties.

## Keys

- **Data key** (`DataKey`): generations of 32 random bytes, each with a UUID. The first, the **root**, is made by the
  library's first device; its ID is the **library ID**. Each key epoch adds a generation. Files are sealed under the
  head epoch's key and opened under the one their header names.
- **Derived keys**, each HMAC-SHA256(key, label ‖ 0x01): a seal key per generation (`lightview-sync seal`); from the
  root only, the name, tag and item keys (`lightview-sync names`, `… tags`, `… items`).
- **Device keys** (`DeviceKeys`): an Ed25519 signing key and an X25519 box key per device, kept under the Keystore.
- **Recovery key**: the backup passphrase key ([Encryption envelope](backup-file.md#encryption-envelope)). It wraps
  every data key in each epoch.

`nameOf(logical)` is HMAC-SHA256(name key, logical) as 64 hex. `t` is the first 16 hex of HMAC-SHA256(tag key, kind ‖
0x00 ‖ Drive name).

## Sealed files

`LVSYNC` ‖ version `1` ‖ key ID length (1 byte) ‖ key ID ‖ 12-byte nonce ‖ AES-256-GCM under that generation's seal key,
with associated data `LVSYNC` ‖ version ‖ key ID. The plaintext is a 4-byte big-endian length, that many bytes of gzip,
then zeros up to a power of two of at least 4096 bytes. The gzip holds `{"name": "<logical name>"}`, a 0x00 byte, then
the document. A reader refuses a file whose inner logical name's `nameOf` isn't its Drive name, whose length points past
its end, or whose gzip inflates past its kind's ceiling (`FileKind.most`: entry 1 MiB, batch and index 16 MiB,
copy 64 MiB, epoch and card 64 KiB).

**Signatures.** Every file except packs and epochs carries `s`: base64 Ed25519, by the writer's signing key, of
`lightview-file` ‖ 0x00 ‖ Drive name ‖ 0x00 ‖ SHA-256 of the bytes. A file whose writer (from its logical name) is in
the head's roster and whose `s` doesn't verify is damaged. One whose writer isn't in the roster, or whose key isn't
held, waits unread until the roster or keys change. Packs are checked by Drive's `md5Checksum` against their signed
index.

## Key epochs and cards

An **epoch** (`Epoch.kt`) is `epoch-<id>`, where `id` is the hex SHA-256 of its bytes (at most 64 KiB):
`{"body", "sig"}`. `body` is JSON text; `sig` is the author's base64 Ed25519 signature over `lightview-epoch` ‖ 0x00 ‖ body. The
body's fields, in order: `format` (`lightview-epoch`), `version` and `readVersion` (2), `library` (the root key ID),
`parent` (epoch ID), `by` (author stream), `removed` (streams), `members` (each `stream`, `signKey`, `boxKey`), `key`
(the new key ID), `at` (`[epoch ms, counter]`), `scrypt` (`salt`, `logN`, `r`, `p`), `keys` (each `id`, `wrapped`) and
`boxes`.

- `keys`: every data key the author holds, each a 12-byte nonce ‖ AES-256-GCM under the recovery key (salt in `scrypt`),
  associated data `lightview-epoch <library> <key ID>`.
- `boxes`: one per member except the author: an ephemeral X25519 public key ‖ 12-byte nonce ‖ AES-256-GCM under
  HKDF-SHA256 of the agreement (salt: ephemeral key ‖ `boxKey`; info `lightview-member`), associated data
  `lightview-epoch-box <key ID>`, of `{"passphraseKey": "<base64>", "passphrase": "…"}` (the text if the author knew
  it).
- `at`: the hybrid-logical-clock time of the user's request for the recovery key used; the newest wins.
- The **genesis** has no `parent`, `by`, members, boxes, `at` or signature. Its key is the root, wrapped with nonce
  HMAC-SHA256(passphrase key, `lightview-genesis <key ID>`).
- Readers refuse an epoch not named by its hash, with another scrypt cost, lacking its `key` or the root in `keys`, or
  with over 256 keys or 64 members, boxes or removed streams.

A **card** is `card/<stream>/<epoch id>`, sealed under that epoch's key and signed, written when a device joins:
`{"format": "lightview-card", "version": 3, "readVersion": 3, "stream", "epoch", "signKey", "boxKey"}`. An epoch's
**roster** is its members less those it removes, plus its cards; the next epoch boxes its key to each. Only streams an
epoch names may author its children, except at the genesis, where its cards may.

**The head** (`EpochTree`): from a trusted root (the epoch the device took last, or one the recovery key opens), a child
is **signed** when its author is one of its parent's authors, signed it, and doesn't remove itself. At a fork, a signed
child is **overruled** when an epoch on another branch removes one of its authors. The head follows the signed, not
overruled child with the smallest ID. Where every child is overruled the library is **contested**, and nothing is
written until the user gives a device the recovery key. A vanished epoch a device still needs is uploaded again (same
bytes, same name). Epochs superseded or off the chain for 30 days are deleted with their cards.

## Choice batches

`ops/<stream>/<seq>`, from 0: `{"format": "lightview-choice-batch", "version": 5, "readVersion": 5, "stream", "ops"}`,
with operations as in [choices.json](backup-file.md#choicesjson). A device merges every other device's batches. A
device's batches are deleted once one of its copies covers them.

## Device entries

`dev/<stream>`, rewritten in place (bytes and `s` in one request) by its device only, at most every 6 hours unless its
content changes. Format `lightview-device`, version 7, with fields `stream`, `name`, `model`, `appVersion`, `lastSeen`;
`seq`, which rises with every write and is counted on the phone first; `opsNext`, its next batch number; `head`, the
epoch it took last; `copies`, each with `seq`, `at`, `level`, `bytes` and `opsNext`; and `condemned`, its packs due for
deletion, each with `pack` (logical name) and `since`.

Readers keep each device's highest `seq`, `opsNext`, newest copy and `head`. An entry saying less of any is a
**rollback**: reported, never acted on, except one naming no copy. An entry whose `stream` isn't its logical name's is
refused. A device finding its own entry ahead of its count starts a new stream.

## Items, packs and indexes

At sync level `details` or `complete` (`EngineSettings.syncBackup`, default `data`), a device uploads items.

- **Item**: one content's data of one kind, a small ZIP in the backup's `content/<fingerprint>/` layout. Kind `details`
  holds the record, header blocks, tag dump, and the thumbnail when made from a preview; kind `preview` holds a record
  and `preview.webp`. Its ID is the first 32 hex of HMAC-SHA256(item key, fingerprint ‖ 0x00 ‖ kind ‖ 0x00 ‖ item
  version, 1 for both kinds). Items never change.
- **Pack** `pack/<stream>/<n>`: items of one kind and capture month, up to about 32 MiB, concatenated and padded with
  zeros to a whole MiB. Each item is a 12-byte nonce ‖ AES-256-GCM under the current seal key, with associated data
  `LVITEM` ‖ key ID ‖ 0x00 ‖ pack logical name ‖ 0x00 ‖ item ID. An item names no key: a reader tries each generation,
  newest first. A pack whose `md5Checksum` doesn't match what was sent is deleted before any index names it.
- **Index** `idx/<stream>/<n>`, written once its pack checks out, read once by every device and kept. Format
  `lightview-pack-index`, version 2: `pack` (must be the index's own), `bytes`, `md5` (hex), `at`, and `items`, each
  with `id`, `fingerprint`, `kind`, `version`, `offset`, `length`, `month` (`yyyy-MM` or `unknown`) and an optional
  `hint` (the content key `<file ID>|<size>|<modifiedAt>`). Nobody fetches from a condemned pack.

## Dated copies

`copy/<stream>/<seq>`, a device's automatic backup, numbered by its entry's `seq`. Format `lightview-copy`, version 5:
`stream`, `seq`, `at` (a label), `appVersion`, `level`, `folders` (as in the manifest), `opsNext`, `choices`, `items`.

- `choices`: every key's winning operation, removals included, plus each album's first `album` operation. They cover the
  device's batches before `opsNext`.
- `items`: the sorted IDs of every present item holding what the device keeps at `level`, outside condemned packs.
- **Commit order**: packs and indexes uploaded and checked; the copy written, read back and compared; the entry
  rewritten to list it; then expired copies, covered batches and the device's orphans (unlisted copies up to its `seq`,
  packs without an index) deleted through a journal on the phone.
- **Retention** (`Retention`): of a device's own copies, the newest; the newest of each of the last 7 days that have
  one; the newest of each of the 4 ISO weeks before those. Copies rank by `seq`; a future date counts as today.

## Pack expiry

An item lives while any kept copy of any device lists it (`PackGc`). Only a pack's writer deletes it.

1. The live set is every item listed by every copy every entry names. If any can't be read, nothing is deleted.
2. A pack with no live item, written at least 14 days ago, is condemned in its writer's entry.
3. A condemned pack still dead 7 days later is deleted, index first. One that lives again is no longer condemned.
4. Removing a device deletes its entry and copies once its removal epoch is in the head's chain. 30 days later, the
   head's member with the lowest stream among those seen in the last 30 days collects its packs by the same steps.

## Deletion marks

Deleting all of Light View's data first writes `deleted-<library ID>` for every library listed: plain, unsigned JSON
`{"library", "device", "at"}`. The name alone marks the library; marks are never deleted. No device joins, writes to or
puts back a marked library, and a device that finds the mark deletes the files carrying its key's tags. Every other file
is then deleted, 8 at a time, epochs and cards last.

## Who reads and writes what

| Stage | Reads | Writes or deletes |
|---|---|---|
| Keys | epochs, cards, deletion marks | epochs, its card, marks; removed devices' entries and copies; old epochs |
| Choices | listing and change feed; others' batches, entries, indexes; a peer's newest copy when batches were missed | its batches and entry |
| Upload | indexes it knows | its packs and indexes |
| Copy | entries, and the copies they name | its copy and entry; its expired copies, covered batches, dead packs |
| Fetch | ranges of others' packs | nothing |

Every transfer counts towards the day's data use. Packs, copies written and copies read for the live set wait for room
within the daily limit; choices, entries and epochs don't.

## Versions

Every app-folder reader accepts only its current version: it checks documents with `oldest` equal to `current`
(`io/DocumentVersion.kt`). A document with a lower `version` is passed over as if absent. One with a higher
`readVersion` is never written over; for a choice batch, device entry or epoch, the user is told to update. A new item
kind in an index, or a new copy level in an entry, is skipped.
