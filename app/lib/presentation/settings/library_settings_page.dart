// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/outcome.dart';
import '../../domain/models/settings.dart';
import '../../domain/models/storage_use.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/sheet.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../common_text.dart';
import 'settings_text.dart';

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
    // Only whether backup is on and when it last ran: its progress pushes would rebuild the
    // whole page.
    final backup = ref.watch(syncStatusProvider.select((s) => (on: s.value?.on, last: s.value?.lastSynced)));
    return PageScaffold(
      title: 'Library',
      body: AsyncBody(
        values: [status, settings, estimates],
        errorTitle: loadFailed,
        retryLabel: tryAgain,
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
                title: 'Backup',
                subtitle: switch (backup) {
                  (on: true, last: final last?) => 'On · last ${formatWhen(last)}',
                  (on: true, last: null) => 'On',
                  (on: false, last: _) => 'Off',
                  (on: null, last: _) => null,
                },
                onTap: () => context.push(Routes.settingsBackup),
              ),
              const GroupTitle('Limits'),
              ListRow(
                title: paused ? 'Resume' : 'Pause',
                subtitle: paused
                    ? _paused(s.pause)
                    : 'Stops checking Drive and using data in the background. Opening a photo still loads it.',
                onTap: paused
                    ? () => settingsClient.updateSettings(const SetPause(Running()))
                    : () => _pause(context, ref),
              ),
              ListRow(
                title: 'Daily data limit',
                subtitle: switch (s.dailyLimit) {
                  DailyLimit.notSet =>
                    '${_limitText(s.dailyLimit)} · '
                        '${dataUsedText(st.usedTodayBytes, s.dailyLimit)}',
                  _ => dataUsedText(st.usedTodayBytes, s.dailyLimit),
                },
                onTap: () => _limit(context, ref, s.dailyLimit),
              ),
              const GroupTitle('Mobile data'),
              RadioGroup<MobileData>(
                groupValue: s.mobileData,
                onChanged: (m) => settingsClient.updateSettings(SetMobileData(m!)),
                child: Column(
                  children: [
                    for (final m in MobileData.values)
                      RadioListTile(value: m, title: Text(_mobile(m)), subtitle: Text(_mobileDetail(m))),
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
                      RadioListTile(value: e.scope, title: Text(_scope(e.scope)), subtitle: Text(_estimate(e))),
                  ],
                ),
              ),
              if (pending > 0)
                ListRow(
                  title: 'Download ${formatCount(pending)} previews now',
                  subtitle: 'Ignores the charging rule; keeps the daily data limit.',
                  onTap: () async {
                    if (await device.downloadPreviewsNow() is Failed && context.mounted) {
                      showToast(context, notNow, kind: ToastKind.error);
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
            for (final limit in DailyLimit.values) RadioListTile(value: limit, title: Text(_limitText(limit))),
          ],
        ),
      ),
    );
    if (limit != null) await settingsClient.updateSettings(SetDailyLimit(limit));
  }
}

String _paused(Pause pause) => switch (pause) {
  PausedUntil(:final until) => 'Paused until ${formatWhen(until)}',
  _ => 'Paused until you resume',
};

String _limitText(DailyLimit limit) => switch (limit.bytes) {
  null => 'Not set',
  final bytes => gbText(bytes),
};

String _mobile(MobileData m) => switch (m) {
  MobileData.never => 'Never',
  MobileData.openedOnly => 'Items I open',
  MobileData.everything => 'Everything',
};

String _mobileDetail(MobileData m) => switch (m) {
  MobileData.never => 'Only Wi-Fi, even for a photo you open',
  MobileData.openedOnly => 'Photos you open; background work waits for Wi-Fi',
  MobileData.everything => 'Background work too, within the daily data limit',
};

String _scope(PreviewScope s) => switch (s) {
  PreviewScope.all => 'All photos',
  PreviewScope.lastYear => 'Last 12 months',
  PreviewScope.openedOnly => 'Only ones I open',
};

String _estimate(PreviewEstimate e) {
  if (e.toDownload == 0) return 'All downloaded · ${formatBytes(e.onPhoneBytes)} on this phone';
  final days = switch (e.days) {
    null => '',
    final d => ', $d day${d == 1 ? '' : 's'} at your limit',
  };
  return '${formatCount(e.toDownload)} to download · about ${formatBytes(e.downloadBytes)}$days · '
      '${formatBytes(e.onPhoneBytes)} when done';
}
