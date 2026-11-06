// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/export.dart';
import '../../domain/models/mark.dart';
import '../../ui/format.dart';

/// Marks', albums' and exports' wording, shared by the viewer and the selection; worded
/// as Immich's toasts.
abstract final class ChoiceStrings {
  static String marked(Mark mark, {required bool on, required int count, int notReady = 0}) {
    final n = count == 1 ? '' : ' $count';
    final done = switch ((mark, on)) {
      (Mark.favorite, true) => 'Added$n to favorites',
      (Mark.favorite, false) => 'Removed$n from favorites',
      (Mark.archived, true) => 'Archived$n',
      (Mark.archived, false) => 'Unarchived$n',
      (Mark.hidden, true) => 'Moved$n to Hidden',
      (Mark.hidden, false) => 'Removed$n from Hidden',
    };
    return notReady == 0 ? done : '$done; ${_lower(ChoiceStrings.notReady(notReady))}';
  }

  /// Items whose details aren't read yet have nothing to key a choice by.
  static String notReady(int count) => count == 1
      ? 'This item is still being indexed; try again soon'
      : '$count items are still being indexed; try again soon';

  static String added(String album, {required int count, int notReady = 0}) {
    final done = count == 1 ? 'Added to $album' : 'Added $count to $album';
    return notReady == 0 ? done : '$done; ${_lower(ChoiceStrings.notReady(notReady))}';
  }

  static String removed(int count) => count == 1 ? 'Removed from the album' : 'Removed $count from the album';

  /// Said as the download starts, before the share sheet or the file appears.
  static String preparing(int count, {required bool save}) => switch ((save, count)) {
    (true, 1) => 'Saving the original…',
    (true, _) => 'Saving $count files…',
    (false, 1) => 'Sharing the original…',
    (false, _) => 'Sharing $count files…',
  };

  /// A share or save under way: "Sharing 2 of 3 · 12 MB of 40 MB".
  static String exporting(ExportProgress p) {
    final verb = p.saving ? 'Saving' : 'Sharing';
    final which = p.files > 1 ? ' ${p.file} of ${p.files}' : '';
    return '$verb$which · ${formatBytes(p.bytes)} of ${formatBytes(p.totalBytes)}';
  }

  static String saved(ExportOutcome outcome) {
    final saved = outcome.done == 1 ? 'Saved to Downloads/Light View' : 'Saved ${outcome.done} to Downloads/Light View';
    if (outcome.notDone.isEmpty) return saved;
    final missed = _missed(outcome.notDone, 'saved');
    return outcome.done == 0 ? missed : '$saved; ${_lower(missed)}';
  }

  /// What a share left out; the sheet itself says what went.
  static String notShared(ExportOutcome outcome) => _missed(outcome.notDone, 'shared');

  /// "2 not saved: can't reach Drive", by the reason most of them share.
  static String _missed(List<NotExported> reasons, String verb) {
    final counts = <NotExported, int>{};
    for (final r in reasons) {
      counts[r] = (counts[r] ?? 0) + 1;
    }
    final reason = (counts.entries.toList()..sort((a, b) => b.value.compareTo(a.value))).first.key;
    final which = reasons.length == 1 ? 'Not $verb' : '${reasons.length} not $verb';
    return '$which: ${_why(reason)}';
  }

  static String _why(NotExported reason) => switch (reason) {
    NotExported.hidden => 'hidden items stay in the app',
    NotExported.gone => 'no longer in the library',
    NotExported.waitingForWifi => 'mobile data is set to download nothing',
    NotExported.noPreview => 'no preview on the phone yet',
    NotExported.offline => 'can\'t reach Drive',
    NotExported.signedOut => 'signed out of Drive',
    NotExported.noPermission => 'no access to its folder',
    NotExported.noSpace => 'the phone is full',
    NotExported.unreadable => 'the file couldn\'t be read',
    NotExported.unknown => 'something went wrong',
  };

  static String _lower(String s) => s[0].toLowerCase() + s.substring(1);
}
