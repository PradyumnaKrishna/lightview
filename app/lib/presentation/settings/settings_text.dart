// SPDX-License-Identifier: GPL-3.0-or-later
library;

import '../../domain/models/library_status.dart';
import '../../domain/models/settings.dart';
import '../../ui/format.dart';

String syncStateText(LibraryStatus? s) => switch (s?.state) {
  null => '',
  SyncState.signedOut => 'Signed out',
  SyncState.paused => 'Paused',
  SyncState.storageLow => 'Paused: phone storage is low',
  SyncState.checking => 'Checking for new photos…',
  SyncState.readingDetails => 'Reading photo details · ${s!.detailsLeft} left',
  SyncState.downloadingPreviews => 'Downloading previews · ${s!.previewsLeft} left',
  SyncState.waiting => 'Waiting ${_wait(s!.waitingFor)}',
  SyncState.upToDate => 'Up to date',
};

String _wait(WaitReason? reason) => switch (reason) {
  WaitReason.charging => 'for the charger',
  WaitReason.wifi => 'for Wi-Fi',
  WaitReason.dailyLimit => 'for tomorrow: today\'s data limit is used',
  null => 'for the next run',
};

String dataUsedText(int used, DailyLimit limit) => switch (limit.bytes) {
  null => 'Data used today: ${formatBytes(used)}',
  final bytes => 'Data used today: ${formatBytes(used)} of ${formatBytes(bytes)}',
};

String gbText(int bytes) => '${_gbNumber(bytes)} GB';

String _gbNumber(int bytes) => (bytes / AppSettings.gb).toStringAsFixed(2).replaceFirst(RegExp(r'\.?0+$'), '');
