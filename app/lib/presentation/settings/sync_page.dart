// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/library_status.dart';
import '../../domain/models/outcome.dart';
import '../../domain/models/settings.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/sheet.dart';
import '../../ui/components/status_header.dart';
import '../../ui/components/toast.dart';
import '../../ui/tokens.dart';
import '../common_strings.dart';
import 'settings_strings.dart';

/// Settings › Sync: what checking is doing, pausing, the daily limit and mobile data.
class SyncPage extends ConsumerWidget {
  const SyncPage({super.key});

  static const limits = [10 * AppSettings.gb, 25 * AppSettings.gb, 50 * AppSettings.gb];

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final settingsClient = ref.read(settingsClientProvider);
    final sources = ref.read(sourcesClientProvider);
    final status = ref.watch(statusProvider);
    final settings = ref.watch(settingsProvider);
    return PageScaffold(
      title: SettingsStrings.sync,
      body: AsyncBody(
        values: [status, settings],
        errorTitle: CommonStrings.loadFailed,
        retryLabel: CommonStrings.tryAgain,
        onRetry: () => ref
          ..invalidate(statusProvider)
          ..invalidate(settingsProvider),
        builder: (context) {
          final st = status.requireValue;
          final s = settings.requireValue;
          final checking = st.state == SyncState.checking;
          final busy = checking || st.state == SyncState.readingDetails || st.state == SyncState.downloadingPreviews;
          final paused = s.pause is! Running;
          return ListView(
            children: [
              StatusHeader(
                ok: true,
                icon: switch (st.state) {
                  SyncState.upToDate => Icons.cloud_done_outlined,
                  SyncState.paused || SyncState.waiting => Icons.pause_circle_outline,
                  SyncState.signedOut => Icons.cloud_off_outlined,
                  SyncState.storageLow => Icons.sd_card_alert_outlined,
                  SyncState.checking => Icons.sync,
                  SyncState.readingDetails || SyncState.downloadingPreviews => Icons.downloading,
                },
                title: SettingsStrings.syncState(st),
                lines: [
                  SettingsStrings.lastCheck(st.lastCheck),
                  if (st.nextCheck != null) SettingsStrings.nextCheck(st.nextCheck),
                ],
                actions: [
                  FilledButton.tonal(
                    onPressed: checking
                        ? null
                        : () async {
                            if (await sources.checkNow() is Failed && context.mounted) {
                              showToast(context, CommonStrings.notNow, kind: ToastKind.error);
                            }
                          },
                    child: Text(checking ? SettingsStrings.checking : SettingsStrings.checkNow),
                  ),
                  // What work is doing, file by file: spinning while it works.
                  TextButton.icon(
                    onPressed: () => context.push(Routes.activity),
                    icon: busy
                        ? const SizedBox.square(
                            dimension: IconSizes.small,
                            child: CircularProgressIndicator(strokeWidth: 2),
                          )
                        : const Icon(Icons.timeline),
                    label: const Text(SettingsStrings.activity),
                  ),
                ],
              ),
              const GroupTitle(SettingsStrings.limits),
              ListRow(
                icon: paused ? Icons.play_arrow : Icons.pause,
                title: paused ? SettingsStrings.resume : SettingsStrings.pause,
                subtitle: paused ? SettingsStrings.paused(s.pause) : SettingsStrings.pauseNote,
                onTap: paused
                    ? () => settingsClient.updateSettings(const SetPause(Running()))
                    : () => _pause(context, ref),
              ),
              ListRow(
                icon: Icons.download_outlined,
                title: SettingsStrings.dailyLimit,
                subtitle:
                    '${SettingsStrings.gb(s.dailyBudgetBytes)} · '
                    '${SettingsStrings.today(st.usedTodayBytes, s.dailyBudgetBytes)}',
                onTap: () => _limit(context, ref, s.dailyBudgetBytes),
              ),
              const GroupTitle(SettingsStrings.network),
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
            (SettingsStrings.pauseHour, PausedUntil(now.add(const Duration(hours: 1)))),
            (SettingsStrings.pauseTomorrow, PausedUntil(DateTime(now.year, now.month, now.day + 1))),
            (SettingsStrings.pauseResumed, const PausedIndefinitely()),
          ])
            ListRow(title: label, onTap: () => Navigator.pop(context, pause)),
        ],
      ),
    );
    if (pause != null) await settingsClient.updateSettings(SetPause(pause));
  }

  Future<void> _limit(BuildContext context, WidgetRef ref, int current) async {
    final settingsClient = ref.read(settingsClientProvider);
    final bytes = await showSheet<int>(
      context,
      builder: (context) => RadioGroup<int>(
        groupValue: current,
        onChanged: (bytes) => Navigator.pop(context, bytes),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            for (final bytes in limits) RadioListTile(value: bytes, title: Text(SettingsStrings.gb(bytes))),
            ListRow(
              title: SettingsStrings.custom,
              onTap: () async {
                final gb = await askText(
                  context,
                  title: SettingsStrings.customTitle,
                  action: SettingsStrings.save,
                  initial: '${current ~/ AppSettings.gb}',
                  keyboardType: TextInputType.number,
                  inputFormatters: [FilteringTextInputFormatter.digitsOnly],
                  valid: (text) => (int.tryParse(text) ?? 0) >= 1,
                );
                if (gb != null && context.mounted) Navigator.pop(context, int.parse(gb) * AppSettings.gb);
              },
            ),
          ],
        ),
      ),
    );
    if (bytes != null) await settingsClient.updateSettings(SetDailyBudget(bytes));
  }
}
