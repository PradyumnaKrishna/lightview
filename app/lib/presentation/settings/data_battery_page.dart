// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/settings.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/switch_row.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../common_text.dart';
import 'settings_text.dart';

/// Settings › Data and battery: when background work runs. The daily
/// data limit and pausing as value rows, then per kind of work whether it may use mobile
/// data, and which heavy work waits for the charger. Headings carry the verb and rows are
/// plain nouns, so each reads as one sentence ("Use mobile data for … Previews").
///
/// Syncing collections has no switch: it is a few KB and runs on any network.
class DataBatteryPage extends ConsumerWidget {
  const DataBatteryPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final client = ref.read(settingsClientProvider);
    final settings = ref.watch(settingsProvider);
    return PageScaffold(
      title: 'Data and battery',
      body: AsyncBody(
        values: [settings],
        errorTitle: loadFailed,
        retryLabel: tryAgain,
        onRetry: () => ref.invalidate(settingsProvider),
        builder: (context) {
          final s = settings.requireValue;
          final valueStyle = Theme.of(context).textTheme.bodyLarge?.copyWith(color: context.palette.muted);
          Widget mobile(String title, DataKind kind) => SwitchRow(
            title: title,
            value: s.onMobile.contains(kind),
            onChanged: (on) => client.updateSettings(SetOnMobile(kind, on: on)),
          );
          return ListView(
            padding: const EdgeInsets.only(bottom: Space.xl),
            children: [
              ListRow(
                title: 'Data limit',
                trailing: Text(switch (s.dailyLimit) {
                  DailyLimit.notSet => 'No limit',
                  final limit => '${_limitText(limit)} a day',
                }, style: valueStyle),
                onTap: () => _chooseLimit(context, ref, s.dailyLimit),
              ),
              ListRow(
                title: 'Pause',
                trailing: Text(switch (s.pause) {
                  Running() => 'Off',
                  PausedUntil(:final until) => 'Until ${formatWhen(until)}',
                  PausedIndefinitely() => 'Until you turn it back on',
                }, style: valueStyle),
                onTap: () => _choosePause(context, ref, s.pause),
              ),
              const GroupTitle('Use mobile data for', subtitle: 'Off means Wi-Fi only'),
              mobile('Photos you open', DataKind.opened),
              mobile('Finding new photos', DataKind.check),
              mobile('Photo details', DataKind.details),
              mobile('Previews', DataKind.previews),
              mobile('Backup', DataKind.backup),
              const GroupTitle('Only while charging'),
              SwitchRow(
                title: 'Previews',
                value: s.previewsWhileChargingOnly,
                onChanged: (on) => client.updateSettings(SetPreviewsWhileChargingOnly(on)),
              ),
              SwitchRow(
                title: 'Backup',
                value: s.backupsWhileChargingOnly,
                onChanged: (on) => client.updateSettings(SetBackupsWhileChargingOnly(on)),
              ),
              SwitchRow(
                title: 'Smart features',
                value: s.analysisWhileChargingOnly,
                onChanged: (on) => client.updateSettings(SetAnalysisWhileChargingOnly(on)),
              ),
            ],
          );
        },
      ),
    );
  }

  /// The pause options as radios, Off marked while running and the open-ended pause while it
  /// holds; a timed pause marks none, as its end no longer matches an option's.
  Future<void> _choosePause(BuildContext context, WidgetRef ref, Pause current) async {
    final now = DateTime.now();
    final options = <(String, Pause)>[
      ('Off', const Running()),
      ('For 1 hour', PausedUntil(now.add(const Duration(hours: 1)))),
      ('Until tomorrow', PausedUntil(DateTime(now.year, now.month, now.day + 1))),
      ('Until I turn it back on', const PausedIndefinitely()),
    ];
    final picked = await chooseOne<(String, Pause)>(
      context,
      title: 'Pause background activity',
      options: options,
      current: switch (current) {
        Running() => options.first,
        PausedIndefinitely() => options.last,
        PausedUntil() => null,
      },
      label: (o) => o.$1,
    );
    if (picked != null) await ref.read(settingsClientProvider).updateSettings(SetPause(picked.$2));
  }

  Future<void> _chooseLimit(BuildContext context, WidgetRef ref, DailyLimit current) async {
    final picked = await chooseOne<DailyLimit>(
      context,
      title: 'Background data per day',
      options: DailyLimit.values,
      current: current,
      label: _limitText,
    );
    if (picked != null) await ref.read(settingsClientProvider).updateSettings(SetDailyLimit(picked));
  }
}

String _limitText(DailyLimit limit) => switch (limit.bytes) {
  null => 'No limit',
  final bytes => gbText(bytes),
};
