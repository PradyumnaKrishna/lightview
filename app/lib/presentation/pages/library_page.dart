// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/library_status.dart';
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
import '../../ui/components/faces.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/progress_line.dart';
import '../../ui/components/section_header.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/status_card.dart';
import '../../ui/components/tile_grid.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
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
                action: AppButton(onPressed: () => ref.invalidate(statusProvider), label: context.l10n.commonTryAgain),
              )
            : const StateView.loading(),
      );
    }
    // The last folders read, while they are read again; neither tile is lost when they can't be.
    final (fromDrive, onPhone) = ref.watch(
      libraryFoldersProvider.select(
        (v) => switch (v) {
          AsyncValue(value: final folders?) => (folders.any((f) => !f.onPhone), folders.any((f) => f.onPhone)),
          AsyncError() => (true, true),
          _ => (false, false),
        },
      ),
    );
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
      GridTileItem(icon: Icons.lock_outline, label: l10n.libraryHidden, onTap: () => context.push(Routes.hidden)),
      if (fromDrive)
        GridTileItem(
          icon: Icons.archive_outlined,
          label: l10n.libraryArchive,
          onTap: () => context.push(Routes.archive),
        ),
      if (onPhone)
        GridTileItem(
          icon: Icons.delete_outline_rounded,
          label: l10n.trashTitle,
          onTap: () => context.push(Routes.trash),
        ),
      GridTileItem(
        icon: Icons.folder_outlined,
        label: l10n.libraryCloudFolders,
        onTap: () => context.push(Routes.cloudFolders),
      ),
      GridTileItem(
        icon: Icons.health_and_safety_outlined,
        label: l10n.healthTitle,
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
        padding: Insets.list,
        children: [
          const _Card(),
          if (ref.watch(peopleOnProvider) == true) const _People(),
          TileGrid(items: tiles),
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
  Widget build(BuildContext context, WidgetRef ref) => _card(context, ref) ?? const SizedBox.shrink();

  static Widget? _card(BuildContext context, WidgetRef ref) {
    final state = ref.watch(statusProvider.select((s) => s.value?.state));
    final pause = ref.watch(settingsProvider.select((s) => s.value?.pause));
    if (state == null || pause == null) return null;
    if (pause is! Running) {
      return StatusCard(
        icon: Icons.pause_circle_outline,
        text: _paused(context.l10n, pause),
        action: AppButton(
          emphasis: ButtonEmphasis.tonal,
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

class _People extends ConsumerWidget {
  const _People();

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final people = ref.watch(visiblePeopleProvider);
    final finding = ref.watch(peopleFeatureProvider)?.firstPassFraction;
    return Padding(
      padding: const EdgeInsets.only(bottom: Space.l),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        spacing: Space.m,
        children: [
          SectionHeader(
            context.l10n.peopleTitle,
            padding: const EdgeInsets.fromLTRB(Space.l, Space.l, Space.l, 0),
            action: (label: context.l10n.libraryPeopleViewAll, onPressed: () => context.push(Routes.people)),
          ),
          if (people == null)
            const FaceStripPlaceholder(
              size: FaceSizes.strip,
              captioned: true,
              padding: EdgeInsets.symmetric(horizontal: Space.l),
            )
          else if (people.isNotEmpty)
            FaceStrip(
              items: [...people.where((p) => p.name != null), ...people.where((p) => p.name == null)],
              face: (p) => p.cover,
              size: FaceSizes.strip,
              caption: (p) => p.name,
              padding: const EdgeInsets.symmetric(horizontal: Space.l),
              onTap: (p) => context.push(Routes.person(p.id)),
            ),
          if (finding != null)
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: Space.l),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                spacing: Space.s,
                children: [
                  Text(context.l10n.libraryFindingFaces, style: context.textStyles.muted),
                  ProgressLine(thin: true, value: finding),
                ],
              ),
            ),
        ],
      ),
    );
  }
}

String _paused(AppLocalizations l10n, Pause pause) => switch (pause) {
  PausedUntil(:final until) => l10n.libraryPausedUntil(formatWhen(l10n, until)),
  _ => l10n.libraryPausedUntilResumed,
};
