// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/library_status.dart';
import '../../domain/models/people.dart';
import '../../domain/models/settings.dart';
import '../../domain/models/smart_features.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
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
import '../common_text.dart';
import '../folders/folders_text.dart';
import '../people/faces.dart';
import '../settings/backup_text.dart';
import '../settings/settings_text.dart';

/// The Library tab: a card while something needs
/// the user (paused, a sync problem, storage low, syncing), then the collections as one
/// block of tiles.
class LibraryPage extends ConsumerWidget {
  const LibraryPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    // Everything here reads the engine's state: a spinner until its first status, and why
    // when it gave none. Once it has one, only the fields shown are watched: the status
    // changes every second while work runs.
    if (!ref.watch(statusProvider.select((s) => s.hasValue))) {
      final status = ref.watch(statusProvider);
      return PageScaffold(
        body: status.hasError
            ? StateView.error(
                title: 'Engine unavailable',
                message: formatReason(status.error!),
                action: AppButton(onPressed: () => ref.invalidate(statusProvider), label: tryAgain),
              )
            : const StateView.loading(),
      );
    }
    final folders = ref.watch(libraryFoldersProvider).value;
    final needsOwner =
        ref.watch(statusProvider.select((s) => s.requireValue.needsOwner)) +
        (ref.watch(syncProblemProvider) == null ? 0 : 1);
    final tiles = [
      GridTileItem(icon: Icons.favorite_border, label: 'Favorites', onTap: () => context.push(Routes.favorites)),
      GridTileItem(icon: Icons.archive_outlined, label: 'Archive', onTap: () => context.push(Routes.archive)),
      GridTileItem(icon: Icons.lock_outline, label: 'Hidden', onTap: () => context.push(Routes.hidden)),
      // The library's folders, each with its subfolders and photos.
      GridTileItem(
        icon: Icons.cloud_outlined,
        label: 'Cloud folders',
        detail: switch (folders) {
          null || [] => null,
          final folders =>
            '${countOf(folders.length, 'folder')} · ${countOf(folders.fold(0, (sum, f) => sum + f.photos + f.videos), 'file')}',
        },
        onTap: () => context.push(Routes.cloudFolders),
      ),
      GridTileItem(
        icon: Icons.health_and_safety_outlined,
        label: 'Library health',
        detail: needsOwner == 0 ? 'Nothing needs you' : _needYou(needsOwner),
        badge: needsOwner,
        onTap: () => context.push(Routes.health),
      ),
      GridTileItem(icon: Icons.settings_outlined, label: 'Settings', onTap: () => context.push(Routes.settings)),
    ];
    return PageScaffold(
      body: ListView(
        padding: const EdgeInsets.symmetric(vertical: Space.s),
        children: [
          if (_card(context, ref) case final card?)
            Padding(padding: const EdgeInsets.fromLTRB(Space.l, 0, Space.l, Space.l), child: card),
          TileGrid(items: tiles, top: ref.watch(peopleOnProvider) == true ? const _PeopleTile() : null),
          if (kDebugMode)
            ListRow(title: 'Components', icon: Icons.widgets_outlined, onTap: () => context.push(Routes.kit)),
        ],
      ),
    );
  }

  /// The one card that applies now, the most pressing first.
  static Widget? _card(BuildContext context, WidgetRef ref) {
    final state = ref.watch(statusProvider.select((s) => s.value?.state));
    final settings = ref.watch(settingsProvider).value;
    if (state == null || settings == null) return null;
    if (settings.pause is! Running) {
      return StatusCard(
        icon: Icons.pause_circle_outline,
        text: _paused(settings.pause),
        action: AppButton(
          emphasis: ButtonEmphasis.plain,
          onPressed: () => ref.read(settingsClientProvider).updateSettings(const SetPause(Running())),
          label: 'Resume',
        ),
      );
    }
    if (ref.watch(syncProblemProvider) case final problem?) {
      return StatusCard(
        icon: Icons.sync_problem,
        text: syncProblemText(problem.problem, problem.device),
        onTap: () => context.push(Routes.settingsBackup),
      );
    }
    return switch (state) {
      SyncState.storageLow => const StatusCard(
        icon: Icons.sd_card_alert_outlined,
        text: 'Background data waits: the phone has under 500 MB free',
      ),
      SyncState.checking || SyncState.readingDetails || SyncState.downloadingPreviews => StatusCard(
        icon: Icons.sync,
        // Its progress, so the whole status, only while it shows.
        text: syncStateText(ref.watch(statusProvider).requireValue),
        onTap: () => context.push(Routes.activity),
      ),
      _ => null,
    };
  }
}

/// The People tile, once People is on: how many people, and the four with most photos;
/// a face opens that person, anywhere else People. Hidden people are left out.
class _PeopleTile extends ConsumerWidget {
  const _PeopleTile();

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final people = ref.watch(visiblePeopleProvider) ?? const <Person>[];
    // Named people come first, each by most photos; the tile wants most photos of all.
    final top = ([...people]..sort((a, b) => b.photos.compareTo(a.photos))).take(4).toList();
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
                    Expanded(child: Text('People', style: Theme.of(context).textTheme.bodyLarge)),
                    if (finding != null)
                      Text('Finding faces', style: context.textStyles.muted)
                    else if (people.isNotEmpty)
                      Text(formatCount(people.length), style: context.textStyles.muted),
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

/// "Background data is paused until today 18:00".
String _paused(Pause pause) => switch (pause) {
  PausedUntil(:final until) => 'Background data is paused until ${formatWhen(until)}',
  _ => 'Background data is paused until you resume',
};

String _needYou(int n) => n == 1 ? '1 needs you' : '$n need you';
