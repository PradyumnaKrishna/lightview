// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/album.dart';
import '../../domain/models/settings.dart';
import '../../ui/format.dart';

/// The Library's wording shared by several places, and text computed from values.
abstract final class LibraryStrings {
  static const favorites = 'Favorites';
  static const archive = 'Archive';
  static const hidden = 'Hidden';

  /// "Background data is paused until today 18:00".
  static String paused(Pause pause) => switch (pause) {
    PausedUntil(:final until) => 'Background data is paused until ${formatWhen(until)}',
    _ => 'Background data is paused until you resume',
  };
  static String needYou(int n) => n == 1 ? '1 needs you' : '$n need you';

  static const newAlbum = 'New album';
  static const create = 'Create';

  /// Why an album change did nothing.
  static String albumNotChanged(AlbumChange change) => switch (change) {
    AlbumChange.gone => 'This album no longer exists',
    AlbumChange.invalidName => 'Album names are 1 to 100 characters',
    AlbumChange.notReady => 'This item\'s details aren\'t read yet',
    AlbumChange.done => '',
  };

  /// "12 items".
  static String items(int n) => '$n item${n == 1 ? '' : 's'}';
}
