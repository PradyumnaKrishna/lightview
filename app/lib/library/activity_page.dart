// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';

import '../engine/engine_api.g.dart';
import '../formatting.dart';
import 'settings_page.dart';

/// What the engine is doing, file by file: each folder being listed and each file
/// being read, with its bytes so far, then what just finished and how. Above them,
/// laid out as the Settings and Library pages are (after Immich's), a card with the
/// state and today's downloads, and what is left to do. Asks the engine twice a second
/// while shown.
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
    return Scaffold(
      appBar: AppBar(title: const Text('Activity')),
      body: settingsTileTheme(
        context,
        ListView(
          padding: const EdgeInsets.only(bottom: 32),
          children: [
            StreamBuilder<StatusMessage>(
              stream: widget.statusStream,
              builder: (context, snapshot) =>
                  snapshot.data == null ? const SizedBox.shrink() : _LeftToDo(status: snapshot.data!),
            ),
            const SettingGroupTitle(icon: Icons.play_circle_outline_rounded, title: 'Now'),
            if (activity == null)
              const Center(child: CircularProgressIndicator())
            else if (activity.inFlight.isEmpty)
              const ListTile(title: Text('Nothing is running now.'))
            else
              for (final work in activity.inFlight) _WorkRow(work: work),
            const SettingGroupTitle(icon: Icons.history_rounded, title: 'Recently'),
            if (activity != null && activity.recent.isEmpty) const ListTile(title: Text('Nothing yet.')),
            if (activity != null)
              for (final work in activity.recent) _WorkRow(work: work),
          ],
        ),
      ),
    );
  }
}

/// The state and today's downloads against the limit in a card, then what is left
/// to do, a tile per stage with its count.
class _LeftToDo extends StatelessWidget {
  const _LeftToDo({required this.status});

  final StatusMessage status;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    int sum(int Function(FolderMessage) of) => status.folders.fold(0, (total, f) => total + of(f));
    final (icon, state) = switch (status) {
      StatusMessage(downloadsPaused: true) => (Icons.pause_circle_outline_rounded, 'Downloads are paused'),
      StatusMessage(storagePaused: true) => (Icons.sd_card_alert_outlined, 'Paused: phone storage is low'),
      StatusMessage(indexing: true) => (Icons.sync_rounded, 'Indexing now'),
      StatusMessage(downloadingPreviews: true) => (Icons.downloading_rounded, 'Downloading previews now'),
      _ => (Icons.schedule_rounded, 'Waiting for the next run'),
    };
    final limit = status.dailyBudgetBytes;
    final waiting = sum((f) => f.tilesWaitingForPreview);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Card.outlined(
          margin: const EdgeInsets.fromLTRB(16, 8, 16, 0),
          child: Padding(
            padding: const EdgeInsets.all(16),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  children: [
                    Icon(icon, color: theme.colorScheme.primary),
                    const SizedBox(width: 12),
                    Text(state, style: theme.textTheme.titleMedium),
                  ],
                ),
                const SizedBox(height: 16),
                Text(
                  'Downloaded today: ${formatBytes(status.downloadedTodayBytes)} of ${formatBytes(limit)}',
                  style: theme.textTheme.bodyMedium,
                ),
                const SizedBox(height: 8),
                ClipRRect(
                  borderRadius: const BorderRadius.all(Radius.circular(4)),
                  child: LinearProgressIndicator(
                    minHeight: 6,
                    value: limit > 0 ? (status.downloadedTodayBytes / limit).clamp(0.0, 1.0) : 0,
                  ),
                ),
              ],
            ),
          ),
        ),
        const SettingGroupTitle(icon: Icons.checklist_rounded, title: 'Left to do'),
        Padding(
          padding: const EdgeInsets.symmetric(horizontal: 16),
          child: Row(
            children: [
              _Count(label: 'Details to read', count: sum((f) => f.pendingMetadata)),
              const SizedBox(width: 8),
              _Count(label: 'Previews to download', count: sum((f) => f.pendingMasters)),
              const SizedBox(width: 8),
              _Count(label: 'Thumbnails to make', count: sum((f) => f.pendingThumbnails)),
            ],
          ),
        ),
        if (waiting > 0)
          Padding(
            padding: const EdgeInsets.fromLTRB(20, 8, 20, 0),
            child: Text(
              '$waiting tiles are waiting for a preview'
              '${status.previewScope == PreviewScopeChoice.opened ? ', made when opened' : ''}.',
              style: theme.textTheme.bodyMedium?.copyWith(color: theme.colorScheme.onSurfaceVariant),
            ),
          ),
      ],
    );
  }
}

/// One stage's count in a tile: the number large, what it counts beneath.
class _Count extends StatelessWidget {
  const _Count({required this.label, required this.count});

  final String label;
  final int count;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Expanded(
      child: Card.filled(
        margin: EdgeInsets.zero,
        child: Padding(
          padding: const EdgeInsets.all(12),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                '$count',
                style: theme.textTheme.headlineSmall?.copyWith(
                  color: count == 0 ? theme.colorScheme.onSurfaceVariant : theme.colorScheme.primary,
                  fontWeight: FontWeight.w600,
                ),
              ),
              const SizedBox(height: 4),
              Text(label, style: theme.textTheme.labelMedium),
            ],
          ),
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
