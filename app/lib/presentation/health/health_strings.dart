// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/health.dart';
import '../../domain/models/outcome.dart';
import '../../ui/format.dart';

/// Library health's wording shared by several places, and text computed from values.
abstract final class HealthStrings {
  static const checks = 'Background checks';
  static const retry = 'Retry';
  static const ignore = 'Ignore';

  /// Files complete checks no longer find: hidden on this phone until deleted from it.
  static const gone = 'Gone from Drive';

  static String needCount(int n) => n == 1 ? '1 thing needs you' : '$n things need you';
  static String checksFine(int ok, int all) => '$ok of $all fine';
  static String hiddenItems(int n) => n == 1 ? '1 hidden item' : '$n hidden items';
  static String sweep(String folder, int n) => '$n file${n == 1 ? '' : 's'} not found in $folder';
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

  /// Library health as plain text, for Share report ahead of the diagnostics report:
  /// every check's state, the missing files held, the folders that couldn't be listed
  /// and each problem group's count.
  ///
  /// Like the diagnostics report, it names no file or folder, so only counts, states
  /// and causes appear: a held sweep's folder, an unlisted path and a check's detail
  /// (the listing check names folders) are left out.
  static String report(HealthReport r) {
    final text = StringBuffer('Library health\n\nBackground checks\n');
    for (final c in r.checks) {
      text.writeln('  ${check(c)}: ${severity(c.severity)}${c.ignored ? ' (ignored)' : ''}');
    }
    final missing = r.heldSweeps.fold(0, (n, s) => n + s.missing);
    text
      ..writeln('\nNot found, waiting for you to hide or keep: $missing files in ${r.heldSweeps.length} folders')
      ..writeln('\nFolders that couldn\'t be listed: ${r.unlisted.length}');
    final byCause = <Cause, int>{};
    for (final u in r.unlisted) {
      byCause.update(u.cause, (n) => n + 1, ifAbsent: () => 1);
    }
    for (final MapEntry(key: c, value: n) in byCause.entries) {
      text.writeln('  ${cause(c)}: $n');
    }
    text.writeln('\n$gone: ${r.gone.files + r.gone.hidden}${r.gone.hidden > 0 ? ' (${r.gone.hidden} hidden)' : ''}');
    text.writeln('\nFiles with problems');
    for (final MapEntry(key: g, value: n) in r.groups.entries) {
      text.writeln('  ${group(g)}: ${n.files + n.hidden}${n.hidden > 0 ? ' (${n.hidden} hidden)' : ''}');
    }
    return text.toString();
  }
}
