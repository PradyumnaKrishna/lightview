// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/album.dart';
import '../../domain/models/settings.dart';
import '../../ui/format.dart';

/// The Library's wording.
abstract final class LibraryStrings {
  static const title = 'Library';
  static const favorites = 'Favorites';
  static const archive = 'Archive';
  static const hidden = 'Hidden';
  static const albums = 'Albums';
  static const folders = 'Folders';
  static const foldersDetail = 'As in the cloud';
  static const cloudFolders = 'Cloud folders';
  static const health = 'Library health';
  static const allGood = 'Nothing needs you';
  static const settings = 'Settings';
  static const resume = 'Resume';
  static const storageLow = 'Downloads wait: the phone has under 500 MB free';

  /// "Background downloads are paused until today 18:00".
  static String paused(Pause pause) => switch (pause) {
    PausedUntil(:final until) => 'Background downloads are paused until ${formatWhen(until)}',
    _ => 'Background downloads are paused until you resume',
  };
  static String needYou(int n) => n == 1 ? '1 needs you' : '$n need you';

  static const noFavorites = 'No favorites yet';
  static const noFavoritesMessage = 'Tap the heart on a photo to add it here.';
  static const noArchive = 'Nothing archived';
  static const noArchiveMessage = 'Archived photos leave the timeline but stay in folders, albums and search.';
  static const noHidden = 'Nothing hidden';
  static const emptyAlbum = 'This album is empty';
  static const emptyFolder = 'No photos here';
  static const loadFailed = 'Couldn\'t load this';

  static const unlock = 'Unlock';
  static const showHidden = 'Show hidden items';
  static const hiddenLocked = 'Hidden items are locked';

  static const noAlbums = 'No albums yet';
  static const newAlbum = 'New album';
  static const albumName = 'Album name';
  static const create = 'Create';
  static const cancel = 'Cancel';
  static const rename = 'Rename';
  static const save = 'Save';
  static const useNewestAsCover = 'Use newest as cover';
  static const deleteAlbum = 'Delete album';
  static const deleteAlbumMessage = 'The photos stay in your library.';

  /// Why an album change did nothing.
  static String albumNotChanged(AlbumChange change) => switch (change) {
    AlbumChange.gone => 'This album no longer exists',
    AlbumChange.invalidName => 'Album names are 1 to 100 characters',
    AlbumChange.notReady => 'This item\'s details aren\'t read yet',
    AlbumChange.done => '',
  };
  static const delete = 'Delete';

  /// "3 folders · 120 items", leaving out what there is none of.
  static String folderCounts({required int folders, required int itemCount}) =>
      [if (folders > 0) '$folders folder${folders == 1 ? '' : 's'}', if (itemCount > 0) items(itemCount)].join(' · ');

  /// "12 items".
  static String items(int n) => '$n item${n == 1 ? '' : 's'}';
}
