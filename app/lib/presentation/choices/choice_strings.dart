// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/mark.dart';

/// Marks' and albums' wording, shared by the viewer and the selection.
abstract final class ChoiceStrings {
  static String marked(Mark mark, {required bool on, required int count, int notReady = 0}) {
    final what = count == 1 ? '' : '$count ';
    final done = switch ((mark, on)) {
      (Mark.favorite, true) => count == 1 ? 'Added to favorites' : '${what}added to favorites',
      (Mark.favorite, false) => count == 1 ? 'Removed from favorites' : '${what}removed from favorites',
      (Mark.archived, true) => count == 1 ? 'Archived' : '${what}archived',
      (Mark.archived, false) => count == 1 ? 'Unarchived' : '${what}unarchived',
      (Mark.hidden, true) => count == 1 ? 'Hidden' : '${what}hidden',
      (Mark.hidden, false) => count == 1 ? 'Unhidden' : '${what}unhidden',
    };
    return notReady == 0 ? done : '$done; ${ChoiceStrings.notReady(notReady)}';
  }

  static String notReady(int count) =>
      count == 1 ? 'its details aren\'t read yet, try again shortly' : '$count aren\'t read yet, try again shortly';

  static String added(String album, {required int count, int notReady = 0}) {
    final done = count == 1 ? 'Added to $album' : '$count added to $album';
    return notReady == 0 ? done : '$done; ${ChoiceStrings.notReady(notReady)}';
  }

  static const sharePreview = 'Share preview';
  static const sharePreviewDetail = 'The copy on this phone, at once';
  static const shareOriginal = 'Share original';
  static const shareOriginalDetail = 'Full quality, downloaded first';

  static String notShared(int count, {required bool previews}) => previews
      ? (count == 1 ? 'No preview on the phone yet' : '$count have no preview on the phone yet')
      : (count == 1 ? 'The original couldn\'t be read now' : '$count originals couldn\'t be read now');

  static String saved(int done, int notDone) {
    final saved = done == 1 ? 'Saved to Downloads/Light View' : 'Saved $done to Downloads/Light View';
    if (notDone == 0) return saved;
    final missed = notDone == 1 ? '1 couldn\'t be read now' : '$notDone couldn\'t be read now';
    return done == 0 ? missed[0].toUpperCase() + missed.substring(1) : '$saved; $missed';
  }

  static String removed(int count) => count == 1 ? 'Removed from the album' : '$count removed from the album';
}
