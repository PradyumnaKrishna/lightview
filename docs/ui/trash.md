# Trash

The Trash is Android's own, for the phone's photos only; Drive's go to the [Archive](archive.md). Android deletes what is in it 30 days after it went in, whichever app put it there.

**Library → Trash** opens one grid like any other (`presentation/library/item_grid_page.dart` with `TrashScope`), without dates: what Android deletes next comes first, and each photo says how many days it has left. Only photos the library knows show.

- **Opening** one shows it in the viewer, with the days left where the heart is elsewhere, and only **Restore** and **Delete**: no details, sharing or marks.
- **Holding** one selects, as in every grid, and the same two show in a pill.

**Restore** brings a photo back everywhere at once. **Delete** removes it for good, with no way back and so no undo. Android asks before either, every time, and the engine asks to delete only what is in the trash (`PhoneTrash`).
