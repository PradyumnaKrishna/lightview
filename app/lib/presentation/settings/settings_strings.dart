// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/background_run.dart';
import '../../domain/models/library_status.dart';
import '../../domain/models/settings.dart';
import '../../domain/models/storage_use.dart';
import '../../ui/format.dart';

/// Settings' wording shared by several places, and text computed from values.
abstract final class SettingsStrings {
  static const library = 'Library';
  static const devices = 'Devices';
  static const storage = 'Storage';
  static const background = 'Background';
  static const about = 'About';

  static String syncState(LibraryStatus? s) => switch (s?.state) {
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

  static String _wait(WaitReason? reason) => switch (reason) {
    WaitReason.charging => 'for the charger',
    WaitReason.wifi => 'for Wi-Fi',
    WaitReason.dailyLimit => 'for tomorrow: today\'s data limit is used',
    null => 'for the next run',
  };

  static String nextCheck(DateTime? at) => at == null ? '' : 'Next check after ${formatWhen(at)}';
  static String paused(Pause pause) => switch (pause) {
    PausedUntil(:final until) => 'Paused until ${formatWhen(until)}',
    _ => 'Paused until you resume',
  };
  static String limit(DailyLimit limit) => switch (limit.bytes) {
    null => 'Not set',
    final bytes => gb(bytes),
  };
  static String today(int used, DailyLimit limit) => switch (limit.bytes) {
    null => 'Data used today: ${formatBytes(used)}',
    final bytes => 'Data used today: ${formatBytes(used)} of ${formatBytes(bytes)}',
  };
  static String gb(int bytes) => '${gbNumber(bytes)} GB';

  /// [bytes] as a number of GB, with up to two decimals when not whole: "10", "0.5".
  static String gbNumber(int bytes) => (bytes / AppSettings.gb).toStringAsFixed(2).replaceFirst(RegExp(r'\.?0+$'), '');

  static String mobile(MobileData m) => switch (m) {
    MobileData.never => 'Never',
    MobileData.openedOnly => 'Items I open',
    MobileData.everything => 'Everything',
  };

  static String mobileDetail(MobileData m) => switch (m) {
    MobileData.never => 'Only Wi-Fi, even for a photo you open',
    MobileData.openedOnly => 'Photos you open; background work waits for Wi-Fi',
    MobileData.everything => 'Background work too, within the daily data limit',
  };

  // Previews
  static String downloadNow(int n) => 'Download ${formatCount(n)} previews now';

  static String scope(PreviewScope s) => switch (s) {
    PreviewScope.all => 'All photos',
    PreviewScope.lastYear => 'Last 12 months',
    PreviewScope.openedOnly => 'Only ones I open',
  };

  static String estimate(PreviewEstimate e) {
    if (e.toDownload == 0) return 'All downloaded · ${formatBytes(e.onPhoneBytes)} on this phone';
    final days = switch (e.days) {
      null => '',
      final d => ', $d day${d == 1 ? '' : 's'} at your limit',
    };
    return '${formatCount(e.toDownload)} to download · about ${formatBytes(e.downloadBytes)}$days · '
        '${formatBytes(e.onPhoneBytes)} when done';
  }

  // Storage
  static String usedBy(int bytes) => '${formatBytes(bytes)} used by Light View';
  static String cleared(int bytes) => 'Cleared ${formatBytes(bytes)}';

  static String part(StoragePart p) => switch (p) {
    StoragePart.previews => 'Previews',
    StoragePart.thumbnails => 'Thumbnails',
    StoragePart.details => 'Photo details',
    StoragePart.catalog => 'Catalog',
    StoragePart.originalCache => 'Original cache',
    StoragePart.other => 'Other',
  };

  static String partDetail(StoragePart p) => switch (p) {
    StoragePart.previews => 'Downloaded once, shown full screen',
    StoragePart.thumbnails => 'Made on the phone from previews',
    StoragePart.details => 'Dates, places and cameras, kept so nothing downloads again',
    StoragePart.catalog => 'The library\'s index; rebuilt from the rest',
    StoragePart.originalCache => 'Originals kept after viewing',
    StoragePart.other => 'Albums, favorites and settings: yours alone, so back them up',
  };

  // Background
  static String backgroundState(BackgroundRun? latest) => switch (latest?.outcome) {
    null => 'No background run yet',
    RunOutcome.failed => 'The latest background run failed',
    _ => 'Background work is running well',
  };

  static String run(BackgroundRun r) {
    final work = switch (r.work) {
      RunWork.pipeline => 'Background work',
      RunWork.indexing => 'Index',
      RunWork.previews => 'Previews',
      RunWork.sync => 'Backup',
    };
    final times = r.times > 1 ? ' ×${r.times}' : '';
    final trigger = switch (r.trigger) {
      RunTrigger.periodic => 'scheduled',
      RunTrigger.charger => 'on the charger',
      RunTrigger.now => 'run now',
      RunTrigger.asked => 'new work',
      RunTrigger.followUp => 'continued',
      RunTrigger.job => 'transfer',
      RunTrigger.other => 'other',
    };
    return '$work$times · $trigger';
  }

  static String runDetail(BackgroundRun r) {
    final outcome = switch (r.outcome) {
      RunOutcome.finished => 'finished',
      RunOutcome.timeUp => 'time up, continuing',
      RunOutcome.offline => 'cloud unavailable',
      RunOutcome.stopped => 'stopped',
      RunOutcome.failed => 'failed',
      RunOutcome.paused => 'paused',
      RunOutcome.running => 'running',
    };
    return '$outcome · ${formatWhen(r.started)} · took ${_took(r.took)}';
  }

  static String _took(Duration d) => d.inMinutes > 0 ? '${d.inMinutes} min' : '${d.inSeconds} s';
}
