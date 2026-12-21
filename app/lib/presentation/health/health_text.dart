// SPDX-License-Identifier: GPL-3.0-or-later

import '../../domain/models/health.dart';
import '../../l10n/l10n.dart';
import '../../ui/format.dart';

String? checkFactsText(AppLocalizations l10n, CheckFacts? facts) => switch (facts) {
  ListingFacts(:final folders, :final paused) => [
    if (paused) l10n.healthListingPaused,
    for (final f in folders)
      switch (f.finishedAt) {
        null => l10n.healthListingNever(f.name),
        final at => l10n.healthListingAt(f.name, formatWhen(l10n, at)),
      },
  ].join('\n'),
  DetailsFacts(oldestWaiting: null) => l10n.healthDetailsAllRead,
  DetailsFacts(paused: true) => l10n.healthDetailsPaused,
  DetailsFacts(:final oldestWaiting?, :final budgetSpent) =>
    budgetSpent
        ? l10n.healthDetailsWaitingSinceLimit(formatWhen(l10n, oldestWaiting))
        : l10n.healthDetailsWaitingSince(formatWhen(l10n, oldestWaiting)),
  LastRunFacts(:final at?) => l10n.healthLastFinished(formatWhen(l10n, at)),
  LastRunFacts() => l10n.healthNoRunYet,
  StandbyFacts(:final bucket) => l10n.healthStandby(bucket.name),
  // Tenths of a gigabyte: under the 1 GB the check asks for, whole ones would say 0.
  StorageFacts(:final freeBytes, :final floorBytes, paused: false) when freeBytes >= floorBytes =>
    l10n.healthStorageFree((freeBytes / 1e9).toStringAsFixed(1)),
  StorageFacts(:final freeBytes, :final floorBytes) => l10n.healthStoragePaused(
    freeBytes ~/ 1000000,
    floorBytes ~/ 1000000,
  ),
  null => null,
};

String checkName(AppLocalizations l10n, HealthCheck c) =>
    c.kind == CheckKind.other ? c.label : l10n.healthCheckName(c.kind.name);
