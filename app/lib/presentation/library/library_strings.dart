// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/album.dart';
import '../../domain/models/settings.dart';
import '../../ui/format.dart';

/// The Library's wording shared by several places, and text computed from values.
abstract final class LibraryStrings {
  static const favorites = 'Favorites';
  static const archive = 'Archive';
  static const hidden = 'Hidden';
  static const albums = 'Albums';
  static const folders = 'Folders';
  static const settings = 'Settings';
  static const resume = 'Resume';

  /// "Background downloads are paused until today 18:00".
  static String paused(Pause pause) => switch (pause) {
    PausedUntil(:final until) => 'Background downloads are paused until ${formatWhen(until)}',
    _ => 'Background downloads are paused until you resume',
  };
  static String needYou(int n) => n == 1 ? '1 needs you' : '$n need you';

  static const emptyFolder = 'No photos here';

  static const newAlbum = 'New album';
  static const create = 'Create';
  static const rename = 'Rename';
  static const deleteAlbum = 'Delete album';

  /// Why an album change did nothing.
  static String albumNotChanged(AlbumChange change) => switch (change) {
    AlbumChange.gone => 'This album no longer exists',
    AlbumChange.invalidName => 'Album names are 1 to 100 characters',
    AlbumChange.notReady => 'This item\'s details aren\'t read yet',
    AlbumChange.done => '',
  };

  /// "3 folders · 120 items", leaving out what there is none of.
  static String folderCounts({required int folders, required int itemCount}) =>
      [if (folders > 0) '$folders folder${folders == 1 ? '' : 's'}', if (itemCount > 0) items(itemCount)].join(' · ');

  /// "12 items".
  static String items(int n) => '$n item${n == 1 ? '' : 's'}';
}
