// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/library_status.dart';
import '../../domain/models/people.dart';
import '../../domain/models/settings.dart';
import '../../domain/models/smart_features.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../providers/folders_providers.dart';
import '../../providers/people_providers.dart';
import '../../providers/settings_providers.dart';
import '../../providers/sync_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/progress_line.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/status_card.dart';
import '../../ui/components/tile_grid.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../people/faces.dart';
import '../settings/backup_text.dart';
import '../settings/settings_text.dart';

class LibraryPage extends ConsumerWidget {
  const LibraryPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    // Only the fields shown are watched: the status changes up to once a second while work runs.
    if (!ref.watch(statusProvider.select((s) => s.hasValue))) {
      final status = ref.watch(statusProvider);
      return PageScaffold(
        body: status.hasError
            ? StateView.error(
                title: context.l10n.libraryEngineUnavailable,
                message: formatReason(status.error!),
                action: AppButton(onPressed: () => ref.invalidate(statusProvider), label: context.l10n.commonTryAgain),
              )
            : const StateView.loading(),
      );
    }
    final folders = ref.watch(libraryFoldersProvider).value;
    final needsOwner =
        ref.watch(statusProvider.select((s) => s.requireValue.needsOwner)) +
        (ref.watch(syncProblemProvider) == null ? 0 : 1);
    final l10n = context.l10n;
    final tiles = [
      GridTileItem(
        icon: Icons.favorite_border,
        label: l10n.libraryFavorites,
        onTap: () => context.push(Routes.favorites),
      ),
      GridTileItem(icon: Icons.archive_outlined, label: l10n.libraryArchive, onTap: () => context.push(Routes.archive)),
      if (folders?.any((f) => f.onPhone) ?? false)
        GridTileItem(
          icon: Icons.delete_outline_rounded,
          label: l10n.trashTitle,
          onTap: () => context.push(Routes.trash),
        ),
      GridTileItem(icon: Icons.lock_outline, label: l10n.libraryHidden, onTap: () => context.push(Routes.hidden)),
      GridTileItem(
        icon: Icons.cloud_outlined,
        label: l10n.libraryCloudFolders,
        detail: switch (folders) {
          null || [] => null,
          final folders => l10n.libraryCloudFoldersDetail(
            folders.length,
            folders.fold(0, (sum, f) => sum + f.photos + f.videos),
          ),
        },
        onTap: () => context.push(Routes.cloudFolders),
      ),
      GridTileItem(
        icon: Icons.health_and_safety_outlined,
        label: l10n.healthTitle,
        detail: l10n.libraryNeedsYou(needsOwner),
        badge: needsOwner,
        onTap: () => context.push(Routes.health),
      ),
      GridTileItem(
        icon: Icons.settings_outlined,
        label: l10n.settingsTitle,
        onTap: () => context.push(Routes.settings),
      ),
    ];
    return PageScaffold(
      body: ListView(
        padding: const EdgeInsets.symmetric(vertical: Space.s),
        children: [
          const _Card(),
          TileGrid(items: tiles, top: ref.watch(peopleOnProvider) == true ? const _PeopleTile() : null),
          if (kDebugMode)
            ListRow(title: 'Components', icon: Icons.widgets_outlined, onTap: () => context.push(Routes.kit)),
        ],
      ),
    );
  }
}

/// Its own widget, so a sync's progress rebuilds only the card.
class _Card extends ConsumerWidget {
  const _Card();

  @override
  Widget build(BuildContext context, WidgetRef ref) => switch (_card(context, ref)) {
    final card? => Padding(padding: const EdgeInsets.fromLTRB(Space.l, 0, Space.l, Space.l), child: card),
    null => const SizedBox.shrink(),
  };

  static Widget? _card(BuildContext context, WidgetRef ref) {
    final state = ref.watch(statusProvider.select((s) => s.value?.state));
    final settings = ref.watch(settingsProvider).value;
    if (state == null || settings == null) return null;
    if (settings.pause is! Running) {
      return StatusCard(
        icon: Icons.pause_circle_outline,
        text: _paused(context.l10n, settings.pause),
        action: AppButton(
          emphasis: ButtonEmphasis.plain,
          onPressed: () => ref.read(settingsProvider.notifier).change(const SetPause(Running())),
          label: context.l10n.commonResume,
        ),
      );
    }
    if (ref.watch(syncProblemProvider) case final problem?) {
      return StatusCard(
        icon: Icons.sync_problem,
        text: syncProblemText(context.l10n, problem.problem, problem.device),
        onTap: () => context.push(Routes.settingsBackup),
      );
    }
    return switch (state) {
      SyncState.storageLow => StatusCard(icon: Icons.sd_card_alert_outlined, text: context.l10n.libraryStorageLow),
      SyncState.checking || SyncState.readingDetails || SyncState.downloadingPreviews => StatusCard(
        icon: Icons.sync,
        text: syncStateText(context.l10n, ref.watch(statusProvider).requireValue),
        onTap: () => context.push(Routes.activity),
      ),
      _ => null,
    };
  }
}

class _PeopleTile extends ConsumerWidget {
  const _PeopleTile();

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final people = ref.watch(visiblePeopleProvider) ?? const <Person>[];
    final top = people.take(4).toList();
    final palette = context.palette;
    final finding = ref.watch(peopleFeatureProvider)?.firstPassFraction;
    return InkWell(
      onTap: () => context.push(Routes.people),
      child: Stack(
        children: [
          Padding(
            padding: const EdgeInsets.all(Space.l),
            child: Column(
              spacing: Space.m,
              children: [
                Row(
                  spacing: Space.l,
                  children: [
                    Icon(Icons.people_outline, color: palette.muted),
                    Expanded(child: Text(context.l10n.peopleTitle, style: Theme.of(context).textTheme.bodyLarge)),
                    if (finding != null)
                      Text(context.l10n.libraryFindingFaces, style: context.textStyles.muted)
                    else if (people.isNotEmpty)
                      Text(formatCount(context.l10n, people.length), style: context.textStyles.muted),
                  ],
                ),
                if (top.isNotEmpty)
                  FaceStrip(
                    items: top,
                    face: (p) => p.cover,
                    size: 56,
                    caption: (p) => p.name,
                    onTap: (p) => context.push(Routes.person(p.id)),
                  ),
              ],
            ),
          ),
          if (finding != null)
            Positioned(left: 0, right: 0, bottom: 0, child: ProgressLine(thin: true, value: finding)),
        ],
      ),
    );
  }
}

String _paused(AppLocalizations l10n, Pause pause) => switch (pause) {
  PausedUntil(:final until) => l10n.libraryPausedUntil(formatWhen(l10n, until)),
  _ => l10n.libraryPausedUntilResumed,
};
