// SPDX-License-Identifier: GPL-3.0-or-later
library;

import '../../domain/models/health.dart';
import '../../domain/models/outcome.dart';
import '../../ui/format.dart';

String hiddenItemsText(int n) => n == 1 ? '1 hidden item' : '$n hidden items';

String problemGroupName(ProblemGroup g) => switch (g) {
  ProblemGroup.waiting => 'Waiting to retry',
  ProblemGroup.setAside => 'Set aside after 6 tries',
  ProblemGroup.unreadable => 'Details can\'t be read',
  ProblemGroup.noPreview => 'No preview',
  ProblemGroup.ignored => 'Ignored',
};

/// What a check found, under its name; null when its state says it all.
String? checkFactsText(CheckFacts? facts) => switch (facts) {
  ListingFacts(:final folders) =>
    folders.map((f) => '${f.name}: ${f.finishedAt == null ? 'never' : formatWhen(f.finishedAt!)}').join('\n'),
  DetailsFacts(oldestWaiting: null) => 'Every file\'s details are read',
  DetailsFacts(:final oldestWaiting?, :final budgetSpent) =>
    'Waiting since ${formatWhen(oldestWaiting)}${budgetSpent ? '; today\'s data limit is used up' : ''}',
  LastRunFacts(:final at?) => 'Last finished ${formatWhen(at)}',
  LastRunFacts() => 'No background run has finished yet',
  StandbyFacts(:final bucket) => switch (bucket) {
    StandbyBucket.active => 'Active',
    StandbyBucket.workingSet => 'Working set',
    StandbyBucket.frequent => 'Frequent',
    StandbyBucket.rare => 'Rare: about 10 minutes of background work a day',
    StandbyBucket.restricted => 'Restricted: background work about once a day',
    StandbyBucket.other => 'A bucket this app doesn\'t know',
  },
  // Tenths of a gigabyte: under the 1 GB the check asks for, whole ones would say 0.
  StorageFacts(:final freeBytes, :final floorBytes, paused: false) when freeBytes >= floorBytes =>
    '${(freeBytes / 1e9).toStringAsFixed(1)} GB free',
  // Below the floor, the next pass would pause too.
  StorageFacts(:final freeBytes, :final floorBytes) =>
    '${formatCount(freeBytes ~/ 1000000)} MB free. Background work is paused until '
        '${formatCount(floorBytes ~/ 1000000)} MB are free, then resumes on its own; '
        'nothing kept is deleted to make room.',
  null => null,
};

/// A check's short name; [checkFactsText] says how it stands.
String checkName(HealthCheck c) => switch (c.kind) {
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

String severityText(Severity s) => switch (s) {
  Severity.fine => 'Fine',
  Severity.handled => 'Handled; nothing to do',
  Severity.needsYou => 'Needs you',
  Severity.cantFixHere => 'Can\'t be fixed from the app',
  Severity.unknown => 'Can\'t tell; check it yourself',
};

/// Why a file or folder is here, from its typed cause.
String problemCauseText(Cause c) => switch (c) {
  Cause.offline => 'Couldn\'t reach the cloud',
  Cause.signedOut => 'Signed out of Drive',
  Cause.noPermission => 'Access refused: is it still shared with you?',
  Cause.noSpace => 'The phone is out of space',
  Cause.unreadable => 'The file can\'t be read',
  Cause.unknown => 'Something went wrong',
};
