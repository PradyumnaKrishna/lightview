// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/outcome.dart';
import '../../domain/models/settings.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/sheet.dart';
import '../../ui/components/toast.dart';
import '../common_strings.dart';
import 'backup_strings.dart';
import 'settings_strings.dart';

/// Settings › Library: the way to Backup, pausing, the daily limit
/// and mobile data, and which photos get a preview ahead of being opened (with what each
/// choice costs, as the engine reckons it).
class LibrarySettingsPage extends ConsumerWidget {
  const LibrarySettingsPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final settingsClient = ref.read(settingsClientProvider);
    final device = ref.read(deviceClientProvider);
    final status = ref.watch(statusProvider);
    final settings = ref.watch(settingsProvider);
    final estimates = ref.watch(previewEstimatesProvider);
    // Only whether sync is on: its progress pushes would rebuild the whole page.
    final syncOn = ref.watch(syncStatusProvider.select((s) => s.value?.on));
    return PageScaffold(
      title: SettingsStrings.library,
      body: AsyncBody(
        values: [status, settings, estimates],
        errorTitle: CommonStrings.loadFailed,
        retryLabel: CommonStrings.tryAgain,
        onRetry: () => ref
          ..invalidate(statusProvider)
          ..invalidate(settingsProvider)
          ..invalidate(previewEstimatesProvider),
        builder: (context) {
          final st = status.requireValue;
          final s = settings.requireValue;
          final pending = estimates.requireValue.where((e) => e.scope == s.previewScope).firstOrNull?.toDownload ?? 0;
          final paused = s.pause is! Running;
          return ListView(
            children: [
              ListRow(
                icon: Icons.settings_backup_restore,
                title: 'Backup',
                subtitle: switch (syncOn) {
                  final on? => BackupStrings.sameChoicesState(on: on),
                  null => null,
                },
                trailing: const Icon(Icons.chevron_right),
                onTap: () => context.push(Routes.settingsBackup),
              ),
              const GroupTitle('Limits'),
              ListRow(
                icon: paused ? Icons.play_arrow : Icons.pause,
                title: paused ? 'Resume' : 'Pause',
                subtitle: paused
                    ? SettingsStrings.paused(s.pause)
                    : 'Stops checking Drive and using data in the background. Opening a photo still loads it.',
                onTap: paused
                    ? () => settingsClient.updateSettings(const SetPause(Running()))
                    : () => _pause(context, ref),
              ),
              ListRow(
                icon: Icons.data_usage,
                title: 'Daily data limit',
                subtitle: switch (s.dailyLimit) {
                  DailyLimit.notSet =>
                    '${SettingsStrings.limit(s.dailyLimit)} · '
                        '${SettingsStrings.today(st.usedTodayBytes, s.dailyLimit)}',
                  _ => SettingsStrings.today(st.usedTodayBytes, s.dailyLimit),
                },
                onTap: () => _limit(context, ref, s.dailyLimit),
              ),
              const GroupTitle('Network'),
              RadioGroup<MobileData>(
                groupValue: s.mobileData,
                onChanged: (m) => settingsClient.updateSettings(SetMobileData(m!)),
                child: Column(
                  children: [
                    for (final m in MobileData.values)
                      RadioListTile(
                        value: m,
                        title: Text(SettingsStrings.mobile(m)),
                        subtitle: Text(SettingsStrings.mobileDetail(m)),
                      ),
                  ],
                ),
              ),
              const GroupTitle('Previews'),
              RadioGroup<PreviewScope>(
                groupValue: s.previewScope,
                onChanged: (scope) async {
                  await settingsClient.updateSettings(SetPreviewScope(scope!));
                  ref.invalidate(previewEstimatesProvider);
                },
                child: Column(
                  children: [
                    for (final e in estimates.requireValue)
                      RadioListTile(
                        value: e.scope,
                        title: Text(SettingsStrings.scope(e.scope)),
                        subtitle: Text(SettingsStrings.estimate(e)),
                      ),
                  ],
                ),
              ),
              if (pending > 0)
                ListRow(
                  icon: Icons.download_outlined,
                  title: SettingsStrings.downloadNow(pending),
                  subtitle: 'Ignores the charging rule; keeps the daily data limit.',
                  onTap: () async {
                    if (await device.downloadPreviewsNow() is Failed && context.mounted) {
                      showToast(context, CommonStrings.notNow, kind: ToastKind.error);
                    }
                  },
                ),
            ],
          );
        },
      ),
    );
  }

  Future<void> _pause(BuildContext context, WidgetRef ref) async {
    final settingsClient = ref.read(settingsClientProvider);
    final now = DateTime.now();
    final pause = await showSheet<Pause>(
      context,
      builder: (context) => Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          for (final (label, pause) in [
            ('For 1 hour', PausedUntil(now.add(const Duration(hours: 1)))),
            ('Until tomorrow', PausedUntil(DateTime(now.year, now.month, now.day + 1))),
            ('Until I resume', const PausedIndefinitely()),
          ])
            ListRow(title: label, onTap: () => Navigator.pop(context, pause)),
        ],
      ),
    );
    if (pause != null) await settingsClient.updateSettings(SetPause(pause));
  }

  Future<void> _limit(BuildContext context, WidgetRef ref, DailyLimit current) async {
    final settingsClient = ref.read(settingsClientProvider);
    final limit = await showSheet<DailyLimit>(
      context,
      builder: (context) => RadioGroup<DailyLimit>(
        groupValue: current,
        onChanged: (limit) => Navigator.pop(context, limit),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            for (final limit in DailyLimit.values)
              RadioListTile(value: limit, title: Text(SettingsStrings.limit(limit))),
          ],
        ),
      ),
    );
    if (limit != null) await settingsClient.updateSettings(SetDailyLimit(limit));
  }
}
