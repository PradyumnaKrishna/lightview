# Screen Responsiveness Architecture

Every screen and user action in Light View must feel immediate on a large library (15,000–50,000 items) without spinners, layout jumps, or background work starving interactive reads. This document defines the four-layer pattern every area follows so slow queries and reload storms do not creep back in.

## The four layers

### 1. Indexed SQL and minimal-diff writes

- **Verify query plans at scale.** Every new or changed catalog query on a user-facing path must be checked with `EXPLAIN QUERY PLAN` on a multi-thousand-item dataset.
  - Never wrap an indexed column (`source_id`, `parent_path`, `local_date_time`, `fingerprint`) in `CASE`, `OR`, or expressions that prevent a B-tree range scan; split into two queries when root vs. prefix predicates differ.
  - Drive joins from the small table with `CROSS JOIN` when SQLite would otherwise scan a large table (for example, `skipped_object CROSS JOIN asset` and `user_mark CROSS JOIN processing_state`).
  - Avoid correlated subqueries over heavy views (`metadata_due`, `unshown_asset`) inside a per-row `SELECT` or `SUM`. Aggregate counts in a single pass over the base tables.
  - Avoid re-joining views that duplicate base tables (for example, joining `asset_content` onto `timeline_asset` when `timeline_asset` already joins `asset`, `source_object`, `processing_state`, and `asset_metadata`).
  - Keep existence checks (`hasFolder`) to `EXISTS` lookups on an index — never compute full list payloads just to validate an argument before a write.
- **Write only the diff.** Mirror updates (`LibrarySourceRows.follow`, `PeopleRefresh.write`) must diff current rows against target rows and apply only the changed rows, rather than clearing and re-inserting whole tables and firing spurious notifications across Timeline, Status, and Search.

### 2. Engine-owned read models and background pre-work

- **Hold shared hot state in the engine.** Screens that open repeatedly (`Status`, `People`, `SmartFeatures`, and future folder/timeline read models) read from a shared `StateFlow` / `SharedFlow` owned by their engine component rather than re-running SQLite joins on every subscription.
- **Conflate before querying; pace before deduplicating.**
  - Watch SQLDelight `Query.asFlow()` change signals *without* running SQL inside `combine()`, conflate the triggers, then run one snapshot read on `io` and wait for the pacing interval *before* `distinctUntilChanged()`. Rapid writes that leave counts unchanged must collapse into at most one read per interval, never bypassing the delay or queueing stale snapshots.
- **Move expensive derivation off the UI path.**
  - Review questions and visible cover face crops are prepared on `regroupThread` when regrouping finishes, not lazily on first open.
  - Search vocabulary, gazetteer, and text tower warm via `Search.prepare()` as Search opens.
  - Cold-start timeline priority stays protected (`START_GRACE` holds initial regrouping until the first grid paints).

### 3. Optimistic UI commands without reload storms

- **Keep root streams warm after the first frame.** `HomeShell` subscribes to `smartFeaturesProvider`, `libraryFoldersProvider`, and `peopleProvider` in a post-frame callback so cold-start timeline painting is untouched while Library, People, and Folders open from warm in-memory state.
- **Reflect toggles on frame 0.** Every user toggle (hiding/showing a phone folder in the grid or header, toggling a Drive subfolder, marking items, answering Review cards) updates local UI state immediately (`_asked` / optimistic state), writes only the user's choice in the engine, lets the stream or reload confirm it, and rolls back with an error toast only if the write fails.
- **Reserve steady geometry while loading.** Loading states match the final component's height and shape (`FaceStripPlaceholder`, `FaceAvatar`'s `frameBuilder` grey circle) so content below never jumps and images never flash transparent while decoding.
- **Avoid redundant invalidations.** Do not call manual `ref.invalidate(...)` on top of `Ref.command(..., refresh: [...])`, and prefer stream-driven updates over invalidating broad provider families.

### 4. Transition and motion choreography *(implemented in the UI restyle)*

Animations and route transitions are intentionally deferred to the design-system restyle pass, but new screens should preserve the seams for them:
- Start fetching or pre-warming on tap / route push so the ~200–250 ms page transition absorbs remaining read/decode work.
- Use smooth cross-fades only when a tile or face actually waited for I/O; cached items paint synchronously on frame 0 without fading.
- Preload one step ahead in linear flows (`ViewerItemOpener` ±1 page and face warm-up; `ReviewPage` next question's faces).

## Target latency budgets (15,000-item library on emulator)

| Operation | Budget |
|---|---|
| Hot read-model open (`People.shown()`, warm tabs) | `< 1 ms` |
| Precomputed queries (`questionCount()`, `questions()`, cached face covers) | `< 5 ms` |
| Interactive write (`setMark`, `showSubfolder` existence + write) | `< 5 ms` engine (`0 ms` UI feedback) |
| Folder list / `status.folders()` / `subfolders()` | `< 20 ms` |
| First-screen timeline (`newestDays(60)`, `between(30d)`) | `< 15 ms` |
| Full timeline days (`days(Timeline)`) | `< 25 ms` |
| Background status read rate under rapid catalog writes | `≤ 1 read/s` |

## Checklist before adding a screen, query, or tap

1. **SQL:** Run `EXPLAIN QUERY PLAN` on the new query with realistic row counts; confirm no full scans inside subqueries or views.
2. **Write path:** Does the command validate with an `EXISTS` lookup (not a list query) and write only changed rows?
3. **Read path:** Does opening the screen read a warm engine stream/read model, or will it stall on first open?
4. **UI feedback:** Does tapping update the control on frame 0 with error rollback, and does loading preserve layout height?
5. **Measurement:** Back every performance change with before-and-after timings on the Android emulator.
