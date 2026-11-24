// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/activity.dart';
import '../../domain/models/library_status.dart';
import '../../domain/models/settings.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/progress_line.dart';
import '../../ui/components/section_header.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../common_text.dart';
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
      title: 'Activity',
      body: AsyncBody(
        values: [status, settings],
        errorTitle: loadFailed,
        retryLabel: tryAgain,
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
    final paused = settings.pause is! Running;
    final slowedUntil = activity?.slowedUntil;
    final left = [
      if (status.detailsLeft > 0) '${formatCount(status.detailsLeft)} details to read',
      if (status.previewsLeft > 0) '${formatCount(status.previewsLeft)} previews to download',
      if (status.thumbnailsLeft > 0) '${formatCount(status.thumbnailsLeft)} thumbnails to make',
      if (status.tilesWaiting > 0)
        _tilesWaiting(status.tilesWaiting, onlyOpened: settings.previewScope == PreviewScope.openedOnly),
    ];
    // Sync's stages with work, one line each with what holds it; the card's title names the one running.
    final sync = status.stages.where((s) => s.stage.isSync).toList();
    final analysis = status.stages.where((s) => s.stage == Stage.analysis).firstOrNull;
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
                          final stage? when stage.isSync => syncWorkText(stage, null),
                          Stage.analysis => 'Analysing photos',
                          _ => syncStateText(status),
                        },
                        style: text.titleMedium,
                      ),
                    ),
                    if (paused)
                      AppButton(
                        emphasis: ButtonEmphasis.plain,
                        onPressed: () => ref.read(settingsClientProvider).updateSettings(const SetPause(Running())),
                        label: 'Resume',
                      ),
                  ],
                ),
                if (slowedUntil != null)
                  Text(
                    'Drive asked us to slow down · retrying in ${slowedUntil.difference(DateTime.now()).inSeconds} s',
                  ),
                Text(dataUsedText(status.usedTodayBytes, settings.dailyLimit), style: text.bodySmall),
                if (settings.dailyLimit.bytes case final limit?)
                  ProgressLine(value: (status.usedTodayBytes / limit).clamp(0.0, 1.0)),
              ],
            ),
          ),
        ),
        const SectionHeader('Left to do'),
        if (left.isEmpty && sync.isEmpty && analysis == null)
          ListRow(title: 'Nothing left to do.', subtitle: _nextCheck(status.nextCheck))
        else ...[
          for (final line in left) ListRow(title: line),
          for (final s in sync)
            ListRow(
              title: syncWorkText(s.stage, s.left),
              subtitle: switch (s.waiting) {
                final wait? => stageWaitText(wait),
                null => null,
              },
            ),
          if (analysis != null)
            ListRow(
              title: switch (analysis.left) {
                final n? => 'Analysing photos · ${formatCount(n)} left',
                null => 'Analysing photos',
              },
              subtitle: switch (analysis.waiting) {
                final wait? => stageWaitText(wait),
                null => null,
              },
            ),
        ],
        if (now.isNotEmpty) ...[const SectionHeader('Now'), for (final w in now) _Working(work: w)],
        if (recent.isNotEmpty) ...[
          const SectionHeader('Recently'),
          for (final d in recent)
            ListRow(
              icon: d.result == WorkResult.done ? Icons.check : Icons.close,
              destructive: d.result == WorkResult.failed,
              title: d.name,
              subtitle: '${_done(d)} · ${formatWhen(d.at)}',
            ),
        ],
      ],
    );
  }
}

/// The elapsed time counts up on a one-second clock of its
/// own: the engine pushes only when the work moves, and a folder being listed reads
/// nothing for a while.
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
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: Space.l, vertical: Space.s),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        spacing: Space.xs,
        children: [
          Text('${_stage(work.stage)} · ${work.name}', maxLines: 1, overflow: TextOverflow.ellipsis),
          Text(_progress(work, DateTime.now()), style: Theme.of(context).textTheme.bodySmall),
          ProgressLine(value: total == null || total == 0 ? null : work.bytes / total),
        ],
      ),
    );
  }
}

String _nextCheck(DateTime? at) => at == null ? '' : 'Next check after ${formatWhen(at)}';

String _tilesWaiting(int n, {required bool onlyOpened}) =>
    '${formatCount(n)} ${n == 1 ? 'tile is' : 'tiles are'} waiting for a preview${onlyOpened ? ', made when opened' : ''}';

String _stage(WorkStage s) => switch (s) {
  WorkStage.listing => 'Listing folder',
  WorkStage.readingDetails => 'Reading details',
  WorkStage.downloadingPreview => 'Downloading preview',
  WorkStage.opening => 'Opening',
  WorkStage.analysing => 'Analysing photos',
};

/// "1.2 MB of 4.6 MB · 7 s": bytes read, and the time since [w] started until [now];
/// analysing reads nothing, so only the time.
String _progress(WorkNow w, DateTime now) {
  if (w.stage == WorkStage.analysing) return '${now.difference(w.started).inSeconds} s';
  final bytes = w.total == null ? formatBytes(w.bytes) : '${formatBytes(w.bytes)} of ${formatBytes(w.total!)}';
  return '$bytes · ${now.difference(w.started).inSeconds} s';
}

String _done(WorkDone d) => switch ((d.result, d.why)) {
  (WorkResult.done, _) => 'Done',
  (_, WorkWhy.offline) => 'Couldn\'t reach the cloud',
  (_, WorkWhy.signedOut) => 'Signed out of Drive',
  (_, WorkWhy.noPermission) => 'Access refused',
  (_, WorkWhy.noSpace) => 'The phone is out of space',
  (_, WorkWhy.unreadable) => 'The file can\'t be read',
  (_, WorkWhy.dailyLimit) => 'Today\'s data limit is reached',
  (_, WorkWhy.detailsUnreadable) => 'Its details can\'t be read',
  (_, WorkWhy.undecodable) => 'This phone can\'t decode it',
  (WorkResult.failed, WorkWhy.unknown || null) => 'Failed',
  (WorkResult.stopped, WorkWhy.unknown || null) => 'Stopped',
};
