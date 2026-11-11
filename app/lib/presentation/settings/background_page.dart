// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/background_run.dart';
import '../../domain/models/settings.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/status_header.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../common_strings.dart';
import 'settings_strings.dart';

/// Settings › Background: the answer at a glance,
/// how work runs with the app closed, then Activity, the checks (kept in Library
/// health) and the recent runs, each a page of its own. Share diagnostics is in the app bar.
class BackgroundPage extends ConsumerWidget {
  const BackgroundPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final settingsClient = ref.read(settingsClientProvider);
    final device = ref.read(deviceClientProvider);
    final settings = ref.watch(settingsProvider);
    final runs = ref.watch(runsProvider);
    return PageScaffold(
      title: SettingsStrings.background,
      actions: [
        // Counts and states for asking for help; no file or folder names.
        IconButton(
          icon: const Icon(Icons.share_outlined),
          tooltip: 'Share diagnostics',
          onPressed: () async => device.shareText(await device.diagnostics()),
        ),
      ],
      body: AsyncBody(
        values: [settings, runs],
        errorTitle: CommonStrings.loadFailed,
        retryLabel: CommonStrings.tryAgain,
        onRetry: () => ref.invalidate(runsProvider),
        builder: (context) {
          final s = settings.requireValue;
          final all = runs.requireValue;
          final latest = all.firstOrNull;
          return ListView(
            padding: const EdgeInsets.only(bottom: Space.xxl),
            children: [
              StatusHeader(
                ok: latest?.outcome != RunOutcome.failed,
                title: SettingsStrings.backgroundState(latest),
                lines: [SettingsStrings.latestRun(latest)],
              ),
              const GroupTitle('With the app closed'),
              SwitchListTile(
                value: s.previewsWhileChargingOnly,
                onChanged: (on) => settingsClient.updateSettings(SetPreviewsWhileChargingOnly(on)),
                title: const Text('Previews only while charging'),
                subtitle: const Text('A full battery on its charger counts.'),
              ),
              SwitchListTile(
                value: s.backupsWhileChargingOnly,
                onChanged: (on) => settingsClient.updateSettings(SetBackupsWhileChargingOnly(on)),
                title: const Text('Backups only while charging'),
                subtitle: const Text('Copies to and from Drive. Your choices still sync.'),
              ),
              SwitchListTile(
                value: s.workInForeground,
                onChanged: (on) => settingsClient.updateSettings(SetWorkInForeground(on)),
                title: const Text('Keep working with the app closed'),
                subtitle: const Text('Shows a notification while it works.'),
              ),
              const Divider(height: Space.xxl),
              ListRow(
                title: SettingsStrings.activity,
                subtitle: 'What is being listed, read and downloaded now',
                trailing: const Icon(Icons.chevron_right),
                onTap: () => context.push(Routes.activity),
              ),
              ListRow(
                title: 'Checks',
                subtitle: 'What may hold background work back',
                trailing: const Icon(Icons.chevron_right),
                onTap: () => context.push(Routes.healthChecks),
              ),
              ListRow(
                title: SettingsStrings.recentRuns,
                subtitle: SettingsStrings.latestRun(latest),
                trailing: const Icon(Icons.chevron_right),
                onTap: () => Navigator.of(context).push(MaterialPageRoute<void>(builder: (_) => _RunsPage(runs: all))),
              ),
            ],
          );
        },
      ),
    );
  }
}

/// Every recent run, newest first, alike runs in a row collapsed into one.
class _RunsPage extends StatelessWidget {
  const _RunsPage({required this.runs});

  final List<BackgroundRun> runs;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    return PageScaffold(
      title: SettingsStrings.recentRuns,
      body: ListView(
        children: [
          if (runs.isEmpty) const ListRow(title: 'None yet'),
          for (final r in runs)
            ListRow(
              icon: switch (r.outcome) {
                RunOutcome.finished || RunOutcome.timeUp => Icons.check_circle_outline,
                RunOutcome.offline || RunOutcome.stopped => Icons.pause_circle_outline,
                RunOutcome.failed => Icons.error_outline,
                RunOutcome.running => Icons.sync,
              },
              iconColor: switch (r.outcome) {
                RunOutcome.failed => palette.danger,
                RunOutcome.finished || RunOutcome.timeUp => palette.accent,
                _ => palette.muted,
              },
              title: SettingsStrings.run(r),
              subtitle: SettingsStrings.runDetail(r),
            ),
        ],
      ),
    );
  }
}
