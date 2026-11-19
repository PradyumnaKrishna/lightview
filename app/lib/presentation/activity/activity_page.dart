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
import '../common_strings.dart';
import '../settings/backup_strings.dart';
import '../settings/settings_strings.dart';
import 'activity_strings.dart';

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
        errorTitle: CommonStrings.loadFailed,
        retryLabel: CommonStrings.tryAgain,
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
      if (status.detailsLeft > 0) ActivityStrings.details(status.detailsLeft),
      if (status.previewsLeft > 0) ActivityStrings.previews(status.previewsLeft),
      if (status.thumbnailsLeft > 0) ActivityStrings.thumbnails(status.thumbnailsLeft),
      if (status.tilesWaiting > 0)
        ActivityStrings.tilesWaiting(status.tilesWaiting, onlyOpened: settings.previewScope == PreviewScope.openedOnly),
    ];
    // Sync's stages with work, one line each with what holds it; the card's title names the one running.
    final sync = status.stages.where((s) => s.stage.isSync).toList();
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
                        // One stage runs at a time: a sync stage running means indexing is idle.
                        running != null && running.isSync
                            ? BackupStrings.syncWork(running, null)
                            : SettingsStrings.syncState(status),
                        style: text.titleMedium,
                      ),
                    ),
                    // Pausing is set in Settings › Library, which asks for how long; here only
                    // a pause already set can be lifted.
                    if (paused)
                      AppButton(
                        emphasis: ButtonEmphasis.plain,
                        onPressed: () => ref.read(settingsClientProvider).updateSettings(const SetPause(Running())),
                        label: 'Resume',
                      ),
                  ],
                ),
                if (slowedUntil != null) Text(ActivityStrings.slowed(slowedUntil.difference(DateTime.now()))),
                Text(SettingsStrings.today(status.usedTodayBytes, settings.dailyLimit), style: text.bodySmall),
                if (settings.dailyLimit.bytes case final limit?)
                  ProgressLine(value: (status.usedTodayBytes / limit).clamp(0.0, 1.0)),
              ],
            ),
          ),
        ),
        const SectionHeader('Left to do'),
        if (left.isEmpty && sync.isEmpty)
          ListRow(title: 'Nothing left to do.', subtitle: SettingsStrings.nextCheck(status.nextCheck))
        else ...[
          for (final line in left) ListRow(title: line),
          for (final s in sync)
            ListRow(
              title: BackupStrings.syncWork(s.stage, s.left),
              subtitle: switch (s.waiting) {
                final wait? => BackupStrings.waits(wait),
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
              subtitle: '${ActivityStrings.done(d)} · ${formatWhen(d.at)}',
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
          Text('${ActivityStrings.stage(work.stage)} · ${work.name}', maxLines: 1, overflow: TextOverflow.ellipsis),
          Text(ActivityStrings.progress(work, DateTime.now()), style: Theme.of(context).textTheme.bodySmall),
          ProgressLine(value: total == null || total == 0 ? null : work.bytes / total),
        ],
      ),
    );
  }
}
