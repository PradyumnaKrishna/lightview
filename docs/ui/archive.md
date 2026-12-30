# Archive

Archive is a bin for cloud items. An archived item leaves the timeline, folders, search (its results unless [Collection](search.md) looks in the archive, its counts and the names it suggests), People (faces, counts, covers and the faces Review shows) and every count, as a hidden one does. Unlike Hidden, it needs no screen lock. The mark is a choice like a favorite: it syncs to the library's other devices and goes into backups.

## The page

**Library → Archive** opens a grid of the archived items, newest first, like any other grid (`presentation/library/item_grid_page.dart` with `ArchivedScope`). Selecting items, or opening one in the viewer, offers **Unarchive**. Unarchiving shows an item everywhere again at once, from what the phone still holds.

## After 30 days

30 days after an item was archived, its preview leaves the phone. The grid tile stays, so the page still shows it, and so do the mark, what analysis found and what the catalog is rebuilt from, so a rebuild needs no download. The time counts from the mark, so archiving again on another device starts it again. Items archived before this rule came in count from the upgrade, so nothing left at once.

Unarchiving a cleaned-up item downloads its preview again in the background, within the daily limit and whatever the preview setting, as it was there before. Opening a cleaned-up item in the viewer while it stays archived downloads its preview as for any item without one, and the next clean-up removes it again.

Content another present file still holds, not archived, stays, as kept data is keyed by content; so does content a file not read yet may hold (one of the same size).

The file in the cloud is never touched: deleting it is the user's own step in Drive.
