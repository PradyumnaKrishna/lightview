// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/library_status.dart';
import '../../domain/models/settings.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/status_card.dart';
import '../../ui/components/tile_grid.dart';
import '../../ui/tokens.dart';
import '../folders/folders_strings.dart';
import '../library/library_strings.dart';
import '../settings/settings_strings.dart';

/// The Library tab: a card while something needs
/// the user (paused, storage low, syncing), then the collections as one
/// block of tiles.
class LibraryPage extends ConsumerWidget {
  const LibraryPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final folders = ref.watch(libraryFoldersProvider).value;
    final needsOwner = ref.watch(statusProvider).value?.needsOwner ?? 0;
    final tiles = [
      GridTileItem(
        icon: Icons.favorite_border,
        label: LibraryStrings.favorites,
        onTap: () => context.push(Routes.favorites),
      ),
      GridTileItem(
        icon: Icons.archive_outlined,
        label: LibraryStrings.archive,
        onTap: () => context.push(Routes.archive),
      ),
      GridTileItem(icon: Icons.lock_outline, label: LibraryStrings.hidden, onTap: () => context.push(Routes.hidden)),
      GridTileItem(
        icon: Icons.photo_album_outlined,
        label: LibraryStrings.albums,
        onTap: () => context.push(Routes.albums),
      ),
      GridTileItem(
        icon: Icons.folder_outlined,
        label: LibraryStrings.folders,
        detail: LibraryStrings.foldersDetail,
        onTap: () => context.push(Routes.folder('')),
      ),
      GridTileItem(
        icon: Icons.cloud_outlined,
        label: LibraryStrings.cloudFolders,
        detail: switch (folders) {
          null || [] => null,
          final folders => FoldersStrings.tile(folders.length, folders.fold(0, (sum, f) => sum + f.files)),
        },
        onTap: () => context.push(Routes.cloudFolders),
      ),
      GridTileItem(
        icon: Icons.health_and_safety_outlined,
        label: LibraryStrings.health,
        detail: needsOwner == 0 ? LibraryStrings.allGood : LibraryStrings.needYou(needsOwner),
        badge: needsOwner,
        onTap: () => context.push(Routes.health),
      ),
      GridTileItem(
        icon: Icons.settings_outlined,
        label: LibraryStrings.settings,
        onTap: () => context.push(Routes.settings),
      ),
    ];
    return PageScaffold(
      title: LibraryStrings.title,
      body: ListView(
        padding: const EdgeInsets.symmetric(vertical: Space.s),
        children: [
          if (_card(context, ref) case final card?)
            Padding(padding: const EdgeInsets.fromLTRB(Space.l, 0, Space.l, Space.l), child: card),
          TileGrid(items: tiles),
          if (kDebugMode)
            ListRow(title: 'Components', icon: Icons.widgets_outlined, onTap: () => context.push(Routes.kit)),
        ],
      ),
    );
  }

  /// The one card that applies now, the most pressing first.
  static Widget? _card(BuildContext context, WidgetRef ref) {
    final status = ref.watch(statusProvider).value;
    final settings = ref.watch(settingsProvider).value;
    if (status == null || settings == null) return null;
    if (settings.pause is! Running) {
      return StatusCard(
        icon: Icons.pause_circle_outline,
        text: LibraryStrings.paused(settings.pause),
        action: TextButton(
          onPressed: () => ref.read(settingsClientProvider).updateSettings(const SetPause(Running())),
          child: const Text(LibraryStrings.resume),
        ),
      );
    }
    return switch (status.state) {
      SyncState.storageLow => const StatusCard(icon: Icons.sd_card_alert_outlined, text: LibraryStrings.storageLow),
      SyncState.checking || SyncState.readingDetails || SyncState.downloadingPreviews => StatusCard(
        icon: Icons.sync,
        text: SettingsStrings.syncState(status),
        onTap: () => context.push(Routes.activity),
      ),
      _ => null,
    };
  }
}
