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
import 'backup_strings.dart';
import 'settings_strings.dart';

/// Settings › Library: what checking Drive is doing, the way to
/// Backup, pausing, the daily limit and mobile data, and which photos get a preview ahead
/// of being opened (with what each choice costs, as the engine reckons it).
class LibrarySettingsPage extends ConsumerWidget {
  const LibrarySettingsPage({super.key});

  static const limits = [10 * AppSettings.gb, 25 * AppSettings.gb, 50 * AppSettings.gb];

  /// The daily limit in bytes that [gb] names, such as "0.5" or "12"; null unless it is a
  /// number of GB above 0 (the engine refuses 0).
  static int? customLimit(String gb) {
    final bytes = ((double.tryParse(gb) ?? 0) * AppSettings.gb).round();
    return bytes > 0 ? bytes : null;
  }

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final settingsClient = ref.read(settingsClientProvider);
    final sources = ref.read(sourcesClientProvider);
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
                    child: Text(checking ? 'Checking…' : 'Check now'),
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
                title: paused ? SettingsStrings.resume : SettingsStrings.pause,
                subtitle: paused
                    ? SettingsStrings.paused(s.pause)
                    : 'Stops checking Drive and downloading. Opening a photo still downloads it.',
                onTap: paused
                    ? () => settingsClient.updateSettings(const SetPause(Running()))
                    : () => _pause(context, ref),
              ),
              ListRow(
                icon: Icons.download_outlined,
                title: 'Daily download limit',
                subtitle:
                    '${SettingsStrings.gb(s.dailyBudgetBytes)} · '
                    '${SettingsStrings.today(st.usedTodayBytes, s.dailyBudgetBytes)}',
                onTap: () => _limit(context, ref, s.dailyBudgetBytes),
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
              const GroupTitle(SettingsStrings.previews),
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
                  subtitle: 'Ignores the charging rule; keeps the daily limit.',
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
              title: 'Custom…',
              onTap: () async {
                final gb = await askText(
                  context,
                  title: 'Daily limit in GB',
                  action: 'Save',
                  initial: SettingsStrings.gbNumber(current),
                  keyboardType: const TextInputType.numberWithOptions(decimal: true),
                  inputFormatters: [FilteringTextInputFormatter.allow(RegExp(r'[0-9.]'))],
                  valid: (text) => customLimit(text) != null,
                );
                if (gb != null && context.mounted) Navigator.pop(context, customLimit(gb));
              },
            ),
          ],
        ),
      ),
    );
    if (bytes != null) await settingsClient.updateSettings(SetDailyBudget(bytes));
  }
}
