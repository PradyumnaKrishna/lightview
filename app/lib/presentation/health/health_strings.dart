// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/health.dart';
import '../../domain/models/outcome.dart';
import '../../ui/format.dart';

/// Library health's wording.
abstract final class HealthStrings {
  static const title = 'Library health';
  static const healthy = 'Your library is healthy';
  static const needsYou = 'Needs you';
  static const files = 'Files';
  static const checks = 'Background checks';
  static const report = 'Copy report';
  static const copied = 'Report copied';
  static const retry = 'Retry';
  static const retryAll = 'Retry all';
  static const ignore = 'Ignore';
  static const ignoreAll = 'Ignore all';
  static const stopIgnoring = 'Stop ignoring';
  static const alertAgain = 'Alert again';
  static const fix = 'Fix';
  static const keep = 'Keep';
  static const hide = 'Hide';
  static const open = 'Open';
  static const technical = 'Technical details';
  static const ignored = 'Ignored';
  static const nothing = 'Nothing here';
  static const loadFailed = 'Couldn\'t load this';
  static const tryAgain = 'Try again';
  static const notNow = 'Can\'t right now: signed out or offline';
  static const retrying = 'Trying again';

  static String needCount(int n) => n == 1 ? '1 thing needs you' : '$n things need you';
  static String checksFine(int ok, int all) => '$ok of $all fine';
  static String hiddenItems(int n) => n == 1 ? '1 hidden item' : '$n hidden items';
  static String sweep(String folder, int n) => '$n file${n == 1 ? '' : 's'} not found in $folder';
  static const review = 'Review';
  static const sweepDetail = 'Hide them? They come back if they turn up again.';
  static String tries(ProblemFile f) {
    final last = f.lastTry == null ? '' : ' · last ${formatWhen(f.lastTry!)}';
    final next = f.nextTry == null ? '' : ' · next ${formatWhen(f.nextTry!)}';
    return 'Tried ${f.attempts} of ${f.maxAttempts} times$last$next';
  }

  static String where(ProblemFile f) => '${f.folder} · ${formatBytes(f.bytes)}';

  static String group(ProblemGroup g) => switch (g) {
    ProblemGroup.waiting => 'Waiting to retry',
    ProblemGroup.setAside => 'Set aside after 6 tries',
    ProblemGroup.unreadable => 'Details can\'t be read',
    ProblemGroup.noPreview => 'No preview',
    ProblemGroup.ignored => 'Ignored',
  };

  /// A check's short name; the engine's detail says how it stands.
  static String check(HealthCheck c) => switch (c.kind) {
    CheckKind.listing => 'Folder listing',
    CheckKind.details => 'Photo details',
    CheckKind.lastRun => 'Background runs',
    CheckKind.batteryExempt => 'Battery optimisation',
    CheckKind.standbyBucket => 'Android standby',
    CheckKind.powerSave => 'Power saving',
    CheckKind.backgroundRestricted => 'Background use',
    CheckKind.samsungSleeping => 'Samsung sleeping apps',
    CheckKind.storage => 'Free space',
    CheckKind.other => c.label,
  };

  static String severity(Severity s) => switch (s) {
    Severity.fine => 'Fine',
    Severity.handled => 'Handled; nothing to do',
    Severity.needsYou => 'Needs you',
    Severity.cantFixHere => 'Can\'t be fixed from the app',
    Severity.unknown => 'Can\'t tell; check it yourself',
  };

  static String action(CheckAction a) => switch (a) {
    CheckAction.allow => 'Allow',
    CheckAction.openSettings => 'Open',
    CheckAction.indexNow => 'Index now',
    CheckAction.readNow => 'Read now',
  };

  /// Why a file or folder is here, from its typed cause.
  static String cause(Cause c) => switch (c) {
    Cause.offline => 'Couldn\'t reach the cloud',
    Cause.signedOut => 'Signed out of Drive',
    Cause.noPermission => 'Access refused: is it still shared with you?',
    Cause.noSpace => 'The phone is out of space',
    Cause.unreadable => 'The file can\'t be read',
    Cause.unknown => 'Something went wrong',
  };
}
