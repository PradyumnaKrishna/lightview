// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/repair.dart';
import '../../ui/format.dart';

/// The repairs' wording: a name per kind, and its cost in words.
abstract final class RepairStrings {
  static const repair = 'Repair';
  static const run = 'Run';
  static const started = 'Started; see Activity';
  static const nothing = 'Nothing to repair';
  static const failed = 'Couldn\'t check what to repair';

  static const notNow = 'Can\'t right now: signed out or offline';

  static String name(RepairOffer offer) => switch (offer.kind) {
    RepairKind.rederive => 'Read details and remake thumbnail',
    RepairKind.previewAgain => 'Download the preview again',
    RepairKind.goneFiles => 'Files gone from Drive',
    RepairKind.extraPreviews => 'Previews outside your setting',
    RepairKind.other => offer.label,
  };

  /// "Free · 3 files", "About 4.1 MB to download", "Frees 96 MB · 310 MB downloads if they come back".
  static String cost(RepairOffer o) {
    final files = '${o.files} file${o.files == 1 ? '' : 's'}';
    if (o.freedBytes > 0) {
      final back = o.comesBackBytes > 0 ? ' · ${formatBytes(o.comesBackBytes)} downloads if needed again' : '';
      return 'Frees ${formatBytes(o.freedBytes)} · $files$back';
    }
    if (o.downloadBytes > 0) return 'About ${formatBytes(o.downloadBytes)} to download, within today\'s limit';
    return 'Free: nothing downloads · $files';
  }
}
