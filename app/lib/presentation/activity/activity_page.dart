// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/activity.dart';
import '../../domain/models/library_status.dart';
import '../../domain/models/settings.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../providers/settings_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/progress_line.dart';
import '../../ui/components/section_header.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../settings/backup_text.dart';
import '../settings/settings_text.dart';

class ActivityPage extends ConsumerWidget {
  const ActivityPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final status = ref.watch(statusProvider);
    final settings = ref.watch(settingsProvider);
    final activity = ref.watch(activityProvider).value;
    return PageScaffold(
      title: context.l10n.activityTitle,
      body: AsyncBody(
        values: [status, settings],
        onRetry: () => ref
          ..invalidate(statusProvider)
          ..invalidate(settingsProvider),
        builder: (context) => _Body(status: status.requireValue, settings: settings.requireValue, activity: activity),
      ),
    );
  }
}

class _Body extends ConsumerWidget {
  const _Body({required this.status, required this.settings, required this.activity});

  final LibraryStatus status;
  final AppSettings settings;
  final ActivitySnapshot? activity;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final text = Theme.of(context).textTheme;
    final l10n = context.l10n;
    final paused = settings.pause is! Running;
    final slowedUntil = activity?.slowedUntil;
    final left = [
      if (status.detailsLeft > 0) l10n.activityDetailsLeft(status.detailsLeft),
      if (status.previewsLeft > 0) l10n.activityPreviewsLeft(status.previewsLeft),
      if (status.thumbnailsLeft > 0) l10n.activityThumbnailsLeft(status.thumbnailsLeft),
      if (status.tilesWaiting > 0)
        settings.previewScope == PreviewScope.openedOnly
            ? l10n.activityTilesWaitingOpened(status.tilesWaiting)
            : l10n.activityTilesWaiting(status.tilesWaiting),
    ];
    final sync = status.stages.where((s) => s.stage.isSync).toList();
    final analysis = ref.watch(analysisStageProvider);
    final running = status.running;
    final now = activity?.now ?? const [];
    final recent = activity?.recent ?? const [];
    return ListView(
      children: [
        Card(
          margin: const EdgeInsets.all(Space.l),
          color: context.palette.surface,
          child: Padding(
            padding: const EdgeInsets.all(Space.l),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              spacing: Space.s,
              children: [
                Row(
                  children: [
                    Expanded(
                      child: Text(
                        // One stage runs at a time: a sync stage or analysis running means indexing is idle.
                        switch (running) {
                          final stage? when stage.isSync => syncWorkText(l10n, stage, null),
                          Stage.analysis => l10n.activityAnalysing,
                          _ => syncStateText(l10n, status),
                        },
                        style: text.titleMedium,
                      ),
                    ),
                    if (paused)
                      AppButton(
                        emphasis: ButtonEmphasis.plain,
                        onPressed: () => ref.read(settingsProvider.notifier).change(const SetPause(Running())),
                        label: l10n.commonResume,
                      ),
                  ],
                ),
                if (slowedUntil != null)
                  Text(l10n.activitySlowedDown(slowedUntil.difference(DateTime.now()).inSeconds)),
                Text(dataUsedText(l10n, status.usedTodayBytes, settings.dailyLimit), style: text.bodySmall),
                if (settings.dailyLimit.bytes case final limit?)
                  ProgressLine(value: (status.usedTodayBytes / limit).clamp(0.0, 1.0)),
              ],
            ),
          ),
        ),
        SectionHeader(l10n.activityLeftToDo),
        if (left.isEmpty && sync.isEmpty && analysis == null)
          ListRow(
            title: l10n.activityNothingLeft,
            subtitle: switch (status.nextCheck) {
              final at? => l10n.activityNextCheck(formatWhen(l10n, at)),
              null => '',
            },
          )
        else ...[
          for (final line in left) ListRow(title: line),
          for (final s in sync)
            ListRow(
              title: syncWorkText(l10n, s.stage, s.left),
              subtitle: switch (s.waiting) {
                final wait? => stageWaitText(l10n, wait),
                null => null,
              },
            ),
          if (analysis != null)
            ListRow(
              title: switch (analysis.left) {
                final n? => l10n.activityAnalysingLeft(n),
                null => l10n.activityAnalysing,
              },
              subtitle: switch (analysis.waiting) {
                final wait? => stageWaitText(l10n, wait),
                null => null,
              },
            ),
        ],
        if (now.isNotEmpty) ...[SectionHeader(l10n.activityNow), for (final w in now) _Working(work: w)],
        if (recent.isNotEmpty) ...[
          SectionHeader(l10n.activityRecently),
          for (final d in recent)
            ListRow(
              icon: d.result == WorkResult.done ? Icons.check : Icons.close,
              destructive: d.result == WorkResult.failed,
              title: d.name,
              subtitle: '${l10n.activityResult(_result(d))} · ${formatWhen(l10n, d.at)}',
            ),
        ],
      ],
    );
  }
}

/// Counts up on a one-second clock of its own: the engine pushes only when the work moves,
/// and a folder being listed reads nothing for a while.
class _Working extends StatefulWidget {
  const _Working({required this.work});

  final WorkNow work;

  @override
  State<_Working> createState() => _WorkingState();
}

class _WorkingState extends State<_Working> {
  late final Timer _clock;

  @override
  void initState() {
    super.initState();
    _clock = Timer.periodic(const Duration(seconds: 1), (_) => setState(() {}));
  }

  @override
  void dispose() {
    _clock.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final work = widget.work;
    final total = work.total;
    final l10n = context.l10n;
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: Space.l, vertical: Space.s),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        spacing: Space.xs,
        children: [
          Text('${l10n.activityStage(work.stage.name)} · ${work.name}', maxLines: 1, overflow: TextOverflow.ellipsis),
          Text(_progress(l10n, work, DateTime.now()), style: Theme.of(context).textTheme.bodySmall),
          ProgressLine(value: total == null || total == 0 ? null : work.bytes / total),
        ],
      ),
    );
  }
}

String _progress(AppLocalizations l10n, WorkNow w, DateTime now) {
  final seconds = l10n.activitySeconds(now.difference(w.started).inSeconds);
  if (w.stage == WorkStage.analysing) return seconds;
  final bytes = switch (w.total) {
    null => formatBytes(l10n, w.bytes),
    final total => l10n.activityBytesOf(formatBytes(l10n, w.bytes), formatBytes(l10n, total)),
  };
  return '$bytes · $seconds';
}

String _result(WorkDone d) => switch ((d.result, d.why)) {
  (WorkResult.done, _) => 'done',
  (_, final why?) when why != WorkWhy.unknown => why.name,
  (WorkResult.failed, _) => 'failed',
  (WorkResult.stopped, _) => 'stopped',
};
