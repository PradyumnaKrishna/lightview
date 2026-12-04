// SPDX-License-Identifier: GPL-3.0-or-later
import '../../l10n/l10n.dart';
import '../../ui/format.dart';

String tileLabel(AppLocalizations l10n, {required bool video, required DateTime at, required int thisYear}) => l10n
    .timelineTileLabel(video ? 'video' : 'photo', formatWeekday(l10n, at, thisYear: thisYear), formatTime(l10n, at));
