// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/background_run.dart';
import '../../domain/models/library_status.dart';
import '../../domain/models/settings.dart';
import '../../domain/models/storage_use.dart';
import '../../ui/format.dart';

/// Settings' wording.
abstract final class SettingsStrings {
  static const title = 'Settings';
  static const sync = 'Sync';
  static const previews = 'Previews';
  static const storage = 'Storage';
  static const backup = 'Backup and restore';
  static const background = 'Background';
  static const about = 'About';

  // Sync
  static const checkNow = 'Check now';
  static const checking = 'Checking…';
  static const activity = 'Activity';
  static const limits = 'Limits';
  static const pause = 'Pause syncing';
  static const resume = 'Resume';
  static const pauseHour = 'For 1 hour';
  static const pauseTomorrow = 'Until tomorrow';
  static const pauseResumed = 'Until I resume';
  static const pauseNote = 'Opening a photo still downloads it.';
  static const dailyLimit = 'Daily download limit';
  static const custom = 'Custom…';
  static const customTitle = 'Daily limit in GB';
  static const save = 'Save';
  static const loadFailed = 'Couldn\'t load this';
  static const notNow = 'Can\'t right now: signed out or offline';
  static const cancel = 'Cancel';
  static const network = 'Network';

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
    WaitReason.dailyLimit => 'for tomorrow: today\'s limit is used',
    null => 'for the next run',
  };

  static String lastCheck(DateTime? at) => at == null ? 'Not checked yet' : 'Last checked ${formatWhen(at)}';
  static String nextCheck(DateTime? at) => at == null ? '' : 'Next check after ${formatWhen(at)}';
  static String paused(Pause pause) => switch (pause) {
    PausedUntil(:final until) => 'Paused until ${formatWhen(until)}',
    _ => 'Paused until you resume',
  };
  static String today(int used, int limit) => 'Today: ${formatBytes(used)} of ${formatBytes(limit)}';
  static String gb(int bytes) => '${bytes ~/ AppSettings.gb} GB';

  static String mobile(MobileData m) => switch (m) {
    MobileData.never => 'Never',
    MobileData.openedOnly => 'Items I open',
    MobileData.everything => 'Everything',
  };

  static String mobileDetail(MobileData m) => switch (m) {
    MobileData.never => 'Only Wi-Fi, even for a photo you open',
    MobileData.openedOnly => 'Photos you open; background work waits for Wi-Fi',
    MobileData.everything => 'Background work too, within the daily limit',
  };

  // Previews
  static String downloadNow(int n) => 'Download ${formatCount(n)} previews now';
  static const downloadNowDetail = 'Ignores the charging rule; keeps the daily limit.';

  static String scope(PreviewScope s) => switch (s) {
    PreviewScope.all => 'All photos',
    PreviewScope.lastYear => 'Last 12 months',
    PreviewScope.openedOnly => 'Only ones I open',
  };

  static String estimate(PreviewEstimate e) {
    if (e.toDownload == 0) return 'All downloaded · ${formatBytes(e.onPhoneBytes)} on this phone';
    return '${formatCount(e.toDownload)} to download · about ${formatBytes(e.downloadBytes)}, '
        '${e.days} day${e.days == 1 ? '' : 's'} at your limit · ${formatBytes(e.onPhoneBytes)} when done';
  }

  // Storage
  static const originalCache = 'Original cache';
  static const originalCacheDetail = 'Originals you viewed or zoomed into, kept for viewing again.';
  static const off = 'Off';
  static const clearCache = 'Clear original cache';
  static const clearCacheDetail = 'Viewing an original again downloads it again';
  static const cacheSize = 'Cache size';
  static const cacheSizeDetail = 'The oldest originals go first';
  static const usedByLabel = 'used by Light View';
  static const freeSpace = 'Free space';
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
    StoragePart.other => 'Albums, choices and settings: yours alone, so back them up',
  };

  // Background
  static const withAppClosed = 'With the app closed';
  static const chargingOnly = 'Download previews only while charging';
  static const chargingOnlyDetail = 'A full battery on its charger counts.';
  static const keepWorking = 'Keep working with the app closed';
  static const keepWorkingDetail = 'Shows a notification while it works.';
  static const recentRuns = 'Recent runs';
  static const noRuns = 'None yet';
  static const activityDetail = 'What is being listed, read and downloaded now';
  static const checks = 'Checks';
  static const checksDetail = 'What may hold background work back';

  static String backgroundState(BackgroundRun? latest) => switch (latest?.outcome) {
    null => 'No background run yet',
    RunOutcome.failed => 'The latest background run failed',
    _ => 'Background work is running well',
  };

  static String latestRun(BackgroundRun? r) => r == null ? 'None yet' : 'Latest: ${run(r)} · ${formatWhen(r.started)}';
  static const shareDiagnostics = 'Share diagnostics';
  static const copied = 'Diagnostics copied';

  static String run(BackgroundRun r) {
    final work = r.work == RunWork.indexing ? 'Index' : 'Previews';
    final times = r.times > 1 ? ' ×${r.times}' : '';
    return '$work$times · ${r.trigger}';
  }

  static String runDetail(BackgroundRun r) {
    final outcome = switch (r.outcome) {
      RunOutcome.finished => 'finished',
      RunOutcome.timeUp => 'time up, continuing',
      RunOutcome.offline => 'cloud unavailable',
      RunOutcome.stopped => 'stopped',
      RunOutcome.failed => 'failed',
      RunOutcome.running => 'running',
    };
    return '$outcome · ${formatWhen(r.started)} · took ${_took(r.took)}';
  }

  static String _took(Duration d) => d.inMinutes > 0 ? '${d.inMinutes} min' : '${d.inSeconds} s';

  // About
  static const tagline = 'A gallery built on your phone, for memories kept in the cloud.';
  static const yours = 'Your photos stay yours';
  static const yoursDetail =
      'The cloud is only ever read. The catalog, previews, albums and search stay on this phone.';
  static const developedBy = 'Developed by';
  static const developer = 'Pradyumna Krishna';
  static const licenceTitle = 'Licence';
  static const licence = 'GNU GPL v3.0 or later';
  static const builtWith = 'Built with';

  /// The work Light View builds on, with what it gives and its licence.
  static const credits = [
    ('Immich', 'Metadata rules, the timeline and viewer designs (AGPL 3.0)'),
    ('rclone', 'Reading the encrypted cloud library (MIT)'),
    ('GeoNames', 'Place names, from geonames.org (CC BY 4.0)'),
    ('Flutter', 'The app\'s interface (BSD)'),
  ];
  static const licences = 'Open-source licences';
  static String version(String v) => 'Version $v';
}
