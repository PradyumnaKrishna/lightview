// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/settings.dart';
import '../../l10n/l10n.dart';
import '../../providers/settings_providers.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/switch_row.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'settings_text.dart';

/// Syncing collections has no switch: it is a few KB and runs on any network.
class DataBatteryPage extends ConsumerWidget {
  const DataBatteryPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final settings = ref.watch(settingsProvider);
    final l10n = context.l10n;
    return PageScaffold(
      title: l10n.settingsDataAndBattery,
      body: AsyncBody(
        values: [settings],
        onRetry: () => ref.invalidate(settingsProvider),
        builder: (context) {
          final s = settings.requireValue;
          final valueStyle = Theme.of(context).textTheme.bodyLarge?.copyWith(color: context.palette.muted);
          Widget mobile(String title, DataKind kind) => SwitchRow(
            title: title,
            value: s.onMobile.contains(kind),
            onChanged: (on) => ref.read(settingsProvider.notifier).change(SetOnMobile(kind, on: on)),
          );
          return ListView(
            padding: const EdgeInsets.only(bottom: Space.xl),
            children: [
              ListRow(
                title: l10n.settingsDataLimit,
                trailing: Text(switch (s.dailyLimit) {
                  DailyLimit.notSet => l10n.settingsDataNoLimit,
                  final limit => l10n.settingsDataPerDay(_limitText(l10n, limit)),
                }, style: valueStyle),
                onTap: () => _chooseLimit(context, ref, s.dailyLimit),
              ),
              ListRow(
                title: l10n.settingsDataPause,
                trailing: Text(switch (s.pause) {
                  Running() => l10n.settingsOff,
                  PausedUntil(:final until) => l10n.settingsDataPausedUntil(formatWhen(l10n, until)),
                  PausedIndefinitely() => l10n.settingsDataPausedIndefinitely,
                }, style: valueStyle),
                onTap: () => _choosePause(context, ref, s.pause),
              ),
              GroupTitle(l10n.settingsDataMobileTitle, subtitle: l10n.settingsDataMobileSubtitle),
              mobile(l10n.settingsDataOpened, DataKind.opened),
              mobile(l10n.settingsDataCheck, DataKind.check),
              mobile(l10n.settingsDataDetails, DataKind.details),
              mobile(l10n.settingsDataPreviews, DataKind.previews),
              mobile(l10n.settingsDataBackup, DataKind.backup),
              GroupTitle(l10n.settingsDataChargingTitle),
              SwitchRow(
                title: l10n.settingsDataPreviews,
                value: s.previewsWhileChargingOnly,
                onChanged: (on) => ref.read(settingsProvider.notifier).change(SetPreviewsWhileChargingOnly(on)),
              ),
              SwitchRow(
                title: l10n.settingsDataBackup,
                value: s.backupsWhileChargingOnly,
                onChanged: (on) => ref.read(settingsProvider.notifier).change(SetBackupsWhileChargingOnly(on)),
              ),
              SwitchRow(
                title: l10n.smartFeaturesTitle,
                value: s.analysisWhileChargingOnly,
                onChanged: (on) => ref.read(settingsProvider.notifier).change(SetAnalysisWhileChargingOnly(on)),
              ),
            ],
          );
        },
      ),
    );
  }

  /// A timed pause marks no option, as its end no longer matches an option's.
  Future<void> _choosePause(BuildContext context, WidgetRef ref, Pause current) async {
    final now = DateTime.now();
    final l10n = context.l10n;
    final options = <(String, Pause)>[
      (l10n.settingsOff, const Running()),
      (l10n.settingsPauseForHour, PausedUntil(now.add(const Duration(hours: 1)))),
      (l10n.settingsPauseUntilTomorrow, PausedUntil(DateTime(now.year, now.month, now.day + 1))),
      (l10n.settingsPauseUntilTurnedOn, const PausedIndefinitely()),
    ];
    final picked = await chooseOne<(String, Pause)>(
      context,
      title: l10n.settingsPauseTitle,
      options: options,
      current: switch (current) {
        Running() => options.first,
        PausedIndefinitely() => options.last,
        PausedUntil() => null,
      },
      label: (o) => o.$1,
    );
    if (picked != null) await ref.read(settingsProvider.notifier).change(SetPause(picked.$2));
  }

  Future<void> _chooseLimit(BuildContext context, WidgetRef ref, DailyLimit current) async {
    final picked = await chooseOne<DailyLimit>(
      context,
      title: context.l10n.settingsDataLimitTitle,
      options: DailyLimit.values,
      current: current,
      label: (limit) => _limitText(context.l10n, limit),
    );
    if (picked != null) await ref.read(settingsProvider.notifier).change(SetDailyLimit(picked));
  }
}

String _limitText(AppLocalizations l10n, DailyLimit limit) => switch (limit.bytes) {
  null => l10n.settingsDataNoLimit,
  final bytes => gbText(l10n, bytes),
};
