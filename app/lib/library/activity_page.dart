// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';

import '../engine/engine_api.g.dart';
import '../formatting.dart';

/// What the engine is doing, file by file: each folder being listed and each file
/// being read, with its bytes so far, then what just finished and how. Above them,
/// what is left to do. Asks the engine twice a second while shown.
class ActivityPage extends StatefulWidget {
  const ActivityPage({super.key, required this.api, required this.statusStream});

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;

  static const refreshEvery = Duration(milliseconds: 500);

  @override
  State<ActivityPage> createState() => _ActivityPageState();
}

class _ActivityPageState extends State<ActivityPage> {
  ActivityMessage? _activity;
  Timer? _timer;

  @override
  void initState() {
    super.initState();
    _refresh();
    _timer = Timer.periodic(ActivityPage.refreshEvery, (_) => _refresh());
  }

  @override
  void dispose() {
    _timer?.cancel();
    super.dispose();
  }

  Future<void> _refresh() async {
    final activity = await widget.api.activity();
    if (mounted) setState(() => _activity = activity);
  }

  @override
  Widget build(BuildContext context) {
    final activity = _activity;
    final textTheme = Theme.of(context).textTheme;
    return Scaffold(
      appBar: AppBar(title: const Text('Activity')),
      body: ListView(
        padding: const EdgeInsets.only(bottom: 32),
        children: [
          StreamBuilder<StatusMessage>(
            stream: widget.statusStream,
            builder: (context, snapshot) =>
                snapshot.data == null ? const SizedBox.shrink() : _LeftToDo(status: snapshot.data!),
          ),
          ListTile(title: Text('Now', style: textTheme.titleSmall)),
          if (activity == null)
            const Center(child: CircularProgressIndicator())
          else if (activity.inFlight.isEmpty)
            const ListTile(title: Text('Nothing is running now.'))
          else
            for (final work in activity.inFlight) _WorkRow(work: work),
          const Divider(),
          ListTile(title: Text('Recently', style: textTheme.titleSmall)),
          if (activity != null && activity.recent.isEmpty) const ListTile(title: Text('Nothing yet.')),
          if (activity != null)
            for (final work in activity.recent) _WorkRow(work: work),
        ],
      ),
    );
  }
}

/// Counts left per stage, and today's downloads against the limit.
class _LeftToDo extends StatelessWidget {
  const _LeftToDo({required this.status});

  final StatusMessage status;

  @override
  Widget build(BuildContext context) {
    int sum(int Function(FolderMessage) of) => status.folders.fold(0, (total, f) => total + of(f));
    final state = switch (status) {
      StatusMessage(downloadsPaused: true) => 'Downloads are paused.',
      StatusMessage(indexing: true) => 'Indexing now.',
      StatusMessage(downloadingPreviews: true) => 'Downloading previews now.',
      _ => 'Waiting for the next run.',
    };
    return Card.outlined(
      margin: const EdgeInsets.fromLTRB(16, 8, 16, 0),
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(state, style: Theme.of(context).textTheme.titleSmall),
            const SizedBox(height: 8),
            Text('Details to read: ${sum((f) => f.pendingMetadata)}'),
            Text('Previews to download: ${sum((f) => f.pendingMasters)}'),
            Text('Thumbnails to make: ${sum((f) => f.pendingThumbnails)}'),
            Text(
              'Tiles waiting for a preview: ${sum((f) => f.tilesWaitingForPreview)}'
              '${status.previewScope == PreviewScopeChoice.opened ? ' (made when opened)' : ''}',
            ),
            Text(
              'Downloaded today: ${formatBytes(status.downloadedTodayBytes)} '
              'of ${formatBytes(status.dailyBudgetBytes)}',
            ),
          ],
        ),
      ),
    );
  }
}

/// One unit of work: its stage, file and bytes, with a progress bar while in flight.
class _WorkRow extends StatelessWidget {
  const _WorkRow({required this.work});

  final WorkItemMessage work;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final total = work.totalBytes;
    final finished = work.finishedAtMillis;
    final elapsed = Duration(milliseconds: (finished ?? DateTime.now().millisecondsSinceEpoch) - work.startedAtMillis);
    final bytes = switch (work.stage) {
      WorkStage.listing => null,
      _ when total != null && total > 0 => '${formatBytes(work.bytesRead)} of ${formatBytes(total)}',
      _ => formatBytes(work.bytesRead),
    };
    final line = [workStageLabel(work.stage), ?bytes, formatDuration(elapsed)].join(' · ');
    final detail = work.detail;
    return ListTile(
      leading: switch (work.outcome) {
        null => Icon(_stageIcon(work.stage), color: colors.primary),
        WorkOutcome.done => Icon(Icons.check_circle_outline, color: colors.primary),
        WorkOutcome.failed => Icon(Icons.error_outline, color: colors.error),
        WorkOutcome.stopped => Icon(Icons.pause_circle_outline, color: colors.tertiary),
      },
      title: Text(work.name.isEmpty ? '(top folder)' : work.name, maxLines: 1, overflow: TextOverflow.ellipsis),
      subtitle: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(line),
          if (detail != null) Text(detail, maxLines: 2, overflow: TextOverflow.ellipsis),
          if (work.outcome == null)
            Padding(
              padding: const EdgeInsets.only(top: 6),
              child: LinearProgressIndicator(
                value: total != null && total > 0 ? (work.bytesRead / total).clamp(0.0, 1.0) : null,
              ),
            ),
        ],
      ),
    );
  }

  static IconData _stageIcon(WorkStage stage) => switch (stage) {
    WorkStage.listing => Icons.folder_open,
    WorkStage.details => Icons.info_outline,
    WorkStage.preview => Icons.image_outlined,
    WorkStage.opening => Icons.open_in_new,
  };
}

/// "Listing folder", "Reading details", "Downloading preview", "Opening".
String workStageLabel(WorkStage stage) => switch (stage) {
  WorkStage.listing => 'Listing folder',
  WorkStage.details => 'Reading details',
  WorkStage.preview => 'Downloading preview',
  WorkStage.opening => 'Opening',
};
