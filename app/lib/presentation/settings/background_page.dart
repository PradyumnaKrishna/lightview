// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/background_run.dart';
import '../../domain/models/settings.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/status_header.dart';
import '../../ui/components/switch_row.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../common_text.dart';

/// Settings › Background: the answer at a glance, how work runs with the app closed, and
/// the recent runs, newest first, alike runs in a row collapsed into one. What work does
/// now is on Activity and the checks are in Library health. Share diagnostics is in the
/// app bar.
class BackgroundPage extends ConsumerWidget {
  const BackgroundPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final settingsClient = ref.read(settingsClientProvider);
    final device = ref.read(deviceClientProvider);
    final settings = ref.watch(settingsProvider);
    final runs = ref.watch(runsProvider);
    return PageScaffold(
      title: 'Background',
      actions: [
        // Counts and states for asking for help; no file or folder names.
        IconButton(
          icon: const Icon(Icons.share_outlined),
          tooltip: 'Share diagnostics',
          onPressed: () => device.shareDiagnostics(''),
        ),
      ],
      body: AsyncBody(
        values: [settings, runs],
        errorTitle: loadFailed,
        retryLabel: tryAgain,
        onRetry: () => ref.invalidate(runsProvider),
        builder: (context) {
          final s = settings.requireValue;
          final all = runs.requireValue;
          final latest = all.firstOrNull;
          final palette = context.palette;
          return ListView(
            padding: const EdgeInsets.only(bottom: Space.xxl),
            children: [
              StatusHeader(ok: latest?.outcome != RunOutcome.failed, title: _backgroundState(latest)),
              const GroupTitle('With the app closed'),
              SwitchRow(
                value: s.previewsWhileChargingOnly,
                onChanged: (on) => settingsClient.updateSettings(SetPreviewsWhileChargingOnly(on)),
                title: 'Previews only while charging',
                subtitle: 'A full battery on its charger counts.',
              ),
              SwitchRow(
                value: s.backupsWhileChargingOnly,
                onChanged: (on) => settingsClient.updateSettings(SetBackupsWhileChargingOnly(on)),
                title: 'Back up only while charging',
                subtitle: 'Uploads to Drive wait for the charger. Albums and favorites still go at once.',
              ),
              SwitchRow(
                value: s.workInForeground,
                onChanged: (on) => settingsClient.updateSettings(SetWorkInForeground(on)),
                title: 'Keep working with the app closed',
                subtitle: 'Shows a notification while it works.',
              ),
              const GroupTitle('Recent runs'),
              if (all.isEmpty) const ListRow(title: 'None yet'),
              for (final r in all)
                ListRow(
                  icon: switch (r.outcome) {
                    RunOutcome.finished || RunOutcome.timeUp => Icons.check_circle_outline,
                    RunOutcome.offline || RunOutcome.stopped || RunOutcome.paused => Icons.pause_circle_outline,
                    RunOutcome.failed => Icons.error_outline,
                    RunOutcome.running => Icons.sync,
                  },
                  iconColor: switch (r.outcome) {
                    RunOutcome.failed => palette.danger,
                    RunOutcome.finished || RunOutcome.timeUp => palette.accent,
                    _ => palette.muted,
                  },
                  title: _run(r),
                  subtitle: _runDetail(r),
                ),
            ],
          );
        },
      ),
    );
  }
}

String _backgroundState(BackgroundRun? latest) => switch (latest?.outcome) {
  null => 'No background run yet',
  RunOutcome.failed => 'The latest background run failed',
  _ => 'Background work is running well',
};

String _run(BackgroundRun r) {
  final work = switch (r.work) {
    RunWork.pipeline => 'Background work',
    RunWork.indexing => 'Index',
    RunWork.previews => 'Previews',
    RunWork.sync => 'Backup',
  };
  final times = r.times > 1 ? ' ×${r.times}' : '';
  final trigger = switch (r.trigger) {
    RunTrigger.periodic => 'scheduled',
    RunTrigger.charger => 'on the charger',
    RunTrigger.now => 'run now',
    RunTrigger.asked => 'new work',
    RunTrigger.followUp => 'continued',
    RunTrigger.job => 'transfer',
    RunTrigger.other => 'other',
  };
  return '$work$times · $trigger';
}

String _runDetail(BackgroundRun r) {
  final outcome = switch (r.outcome) {
    RunOutcome.finished => 'finished',
    RunOutcome.timeUp => 'time up, continuing',
    RunOutcome.offline => 'cloud unavailable',
    RunOutcome.stopped => 'stopped',
    RunOutcome.failed => 'failed',
    RunOutcome.paused => 'paused',
    RunOutcome.running => 'running',
  };
  return '$outcome · ${formatWhen(r.started)} · took ${_took(r.took)}';
}

String _took(Duration d) => d.inMinutes > 0 ? '${d.inMinutes} min' : '${d.inSeconds} s';
