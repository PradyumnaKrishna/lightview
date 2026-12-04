// SPDX-License-Identifier: GPL-3.0-or-later
library;

import '../../domain/models/library_status.dart';
import '../../domain/models/settings.dart';
import '../../l10n/l10n.dart';
import '../../ui/format.dart';

String syncStateText(AppLocalizations l10n, LibraryStatus? s) => switch (s?.state) {
  null => '',
  SyncState.signedOut => l10n.syncStateSignedOut,
  SyncState.paused => l10n.syncStatePaused,
  SyncState.storageLow => l10n.syncStateStorageLow,
  SyncState.checking => l10n.syncStateChecking,
  SyncState.readingDetails => l10n.syncStateReadingDetails(s!.detailsLeft),
  SyncState.downloadingPreviews => l10n.syncStateDownloadingPreviews(s!.previewsLeft),
  SyncState.waiting => l10n.syncStateWaiting(s!.waitingFor?.name ?? 'other'),
  SyncState.upToDate => l10n.syncStateUpToDate,
};

String dataUsedText(AppLocalizations l10n, int used, DailyLimit limit) => switch (limit.bytes) {
  null => l10n.syncDataUsed(formatBytes(l10n, used)),
  final bytes => l10n.syncDataUsedOf(formatBytes(l10n, used), formatBytes(l10n, bytes)),
};

String gbText(AppLocalizations l10n, int bytes) => l10n.settingsGb(_gbNumber(bytes));

String _gbNumber(int bytes) => (bytes / AppSettings.gb).toStringAsFixed(2).replaceFirst(RegExp(r'\.?0+$'), '');
