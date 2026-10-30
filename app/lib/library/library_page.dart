// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../browse/folders_page.dart';
import '../browse/item_grid_page.dart';
import '../browse/selection.dart';
import '../common/tile_grid.dart';
import '../engine/engine_api.g.dart';
import '../formatting.dart';
import '../lock/secure_screen.dart';
import 'activity_page.dart';
import 'add_folder.dart';
import 'background_work.dart';
import 'collections.dart';
import 'problem_files.dart';
import 'settings_page.dart';

/// The Library tab, after Immich's: what needs the user first (paused, held back),
/// the user's marks as pill buttons, then links to folders, cloud folders, files
/// needing attention and settings. An empty library offers to choose a folder.
class LibraryPage extends StatelessWidget {
  const LibraryPage({super.key, required this.api, required this.statusStream, required this.secureScreen});

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;
  final SecureScreen secureScreen;

  static void _tell(BuildContext context, String message) =>
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(message)));

  Future<void> _addFolder(BuildContext context) => addFolder(context, api);

  static Future<void> _confirmRemove(BuildContext context, EngineHostApi api, FolderMessage folder) async {
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: Text('Remove ${folder.displayName}?'),
        content: const Text('Its catalog entries are removed from this phone. Nothing in your Drive changes.'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(context, false), child: const Text('Cancel')),
          FilledButton(onPressed: () => Navigator.pop(context, true), child: const Text('Remove')),
        ],
      ),
    );
    if (confirmed == true && await api.removeFolder(folder.id) == RemoveFolderOutcome.notFound && context.mounted) {
      _tell(context, 'That folder was already removed.');
    }
  }

  void _push(BuildContext context, Widget page) =>
      Navigator.of(context).push(MaterialPageRoute<void>(builder: (_) => page));

  @override
  Widget build(BuildContext context) {
    return StreamBuilder<StatusMessage>(
      stream: statusStream,
      builder: (context, snapshot) {
        final status = snapshot.data;
        final hasFolders = status?.folders.isNotEmpty ?? false;
        return Scaffold(
          appBar: AppBar(
            title: const Text('Library'),
            actions: [
              if (status != null && hasFolders)
                _ActivityButton(
                  status: status,
                  onPressed: () => _push(context, ActivityPage(api: api, statusStream: statusStream)),
                ),
            ],
          ),
          body: switch (status) {
            null when snapshot.hasError => Center(child: Text('Engine unavailable: ${snapshot.error}')),
            null => const Center(child: CircularProgressIndicator()),
            _ when !hasFolders => ListView(
              padding: const EdgeInsets.all(16),
              children: [
                _EmptyLibrary(onChoose: () => _addFolder(context)),
                // Importing choices before the first folder is indexed is fine: they attach later.
                ListTile(
                  leading: const Icon(Icons.settings_outlined),
                  title: const Text('Settings'),
                  onTap: () => _push(context, SettingsPage(api: api, statusStream: statusStream)),
                ),
              ],
            ),
            final status => ListView(
              padding: const EdgeInsets.fromLTRB(0, 8, 0, 32),
              children: [
                // Only what needs the user now, as Immich shows warnings: paused, held back.
                Padding(
                  padding: const EdgeInsets.symmetric(horizontal: 16),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.stretch,
                    children: [
                      if (status.downloadsPaused)
                        _PausedCard(until: status.pausedUntilMillis, onResume: () => api.setDownloadsPaused(false)),
                      if (status.storagePaused) const _StorageLowCard(),
                      BackgroundWorkCard(api: api),
                    ],
                  ),
                ),
                const SizedBox(height: 8),
                // The collections as one block of tiles.
                TileGrid(items: _collections(context, status)),
                const SizedBox(height: 8),
                SettingRow(
                  icon: Icons.settings_outlined,
                  title: 'Settings',
                  subtitle: 'Downloads, previews, storage, privacy',
                  onTap: () => _push(context, SettingsPage(api: api, statusStream: statusStream)),
                ),
              ],
            ),
          },
        );
      },
    );
  }

  /// The Library's destinations: the user's marks, the cloud's folders, and what
  /// needs attention. Hidden shows no count, as it shows nothing until unlocked.
  List<GridTileItem> _collections(BuildContext context, StatusMessage status) {
    final problems = status.problemFiles + status.unlistedFolders;
    ItemGridPage marked(String title, MarkKind kind, String empty, {SelectionScope scope = const LibraryScope()}) =>
        ItemGridPage(
          api: api,
          statusStream: statusStream,
          title: title,
          load: () => api.markedItems(kind),
          scope: scope,
          empty: empty,
        );
    return [
      GridTileItem(
        icon: Icons.favorite_outline_rounded,
        label: 'Favorites',
        onTap: () => _push(
          context,
          marked(
            'Favorites',
            MarkKind.favorite,
            'No favorites yet. Tap the heart in the viewer, or select photos and choose Favorite.',
          ),
        ),
      ),
      GridTileItem(
        icon: Icons.archive_outlined,
        label: 'Archive',
        onTap: () => _push(
          context,
          marked(
            'Archive',
            MarkKind.archived,
            'Nothing archived. Archived photos leave the timeline but stay in folders, albums and search.',
            scope: const ArchiveScope(),
          ),
        ),
      ),
      GridTileItem(
        icon: Icons.lock_outline_rounded,
        label: 'Hidden',
        onTap: () => _push(context, HiddenPage(api: api, statusStream: statusStream, secureScreen: secureScreen)),
      ),
      GridTileItem(
        icon: Icons.folder_outlined,
        label: 'Folders',
        detail: 'As in the cloud',
        onTap: () => _push(context, FoldersPage(api: api, statusStream: statusStream)),
      ),
      GridTileItem(
        icon: Icons.cloud_outlined,
        label: 'Cloud folders',
        detail: _foldersLine(status),
        onTap: () => _push(context, CloudFoldersPage(api: api, statusStream: statusStream)),
      ),
      if (problems > 0)
        GridTileItem(
          icon: Icons.report_outlined,
          label: 'Needing attention',
          detail: status.unlistedFolders > 0 ? 'Folders and files' : 'Files',
          badge: problems,
          onTap: () => _push(context, ProblemFilesPage(api: api, statusStream: statusStream)),
        ),
    ];
  }

  /// "2 folders · 15,640 files", from the folders' latest status.
  static String _foldersLine(StatusMessage status) {
    final files = status.folders.fold(0, (sum, f) => sum + f.presentFiles);
    final count = status.folders.length;
    return '$count ${count == 1 ? 'folder' : 'folders'} · $files files';
  }
}

/// The library folders chosen in the cloud, with how each was last indexed; adding,
/// removing and indexing them.
class CloudFoldersPage extends StatelessWidget {
  const CloudFoldersPage({super.key, required this.api, required this.statusStream});

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;

  @override
  Widget build(BuildContext context) => StreamBuilder<StatusMessage>(
    stream: statusStream,
    builder: (context, snapshot) {
      final status = snapshot.data;
      return Scaffold(
        appBar: AppBar(
          title: const Text('Cloud folders'),
          actions: [
            IconButton(
              tooltip: 'Index now',
              icon: const Icon(Icons.sync),
              onPressed: status != null && status.folders.isNotEmpty && !status.indexing ? api.indexNow : null,
            ),
          ],
          bottom: status?.indexing ?? false
              ? const PreferredSize(preferredSize: Size.fromHeight(4), child: LinearProgressIndicator())
              : null,
        ),
        floatingActionButton: FloatingActionButton.extended(
          onPressed: () => addFolder(context, api),
          icon: const Icon(Icons.create_new_folder_outlined),
          label: const Text('Add folder'),
        ),
        body: switch (status) {
          null => const Center(child: CircularProgressIndicator()),
          final status => ListView(
            padding: const EdgeInsets.fromLTRB(16, 8, 16, 96),
            children: [
              for (final folder in status.folders)
                _FolderCard(
                  folder: folder,
                  onRemove: () => LibraryPage._confirmRemove(context, api, folder),
                  onRepick: () => addFolder(context, api),
                  onResolveHeld: (hide) => api.resolveHeldSweep(folder.id, hide),
                ),
            ],
          ),
        },
      );
    },
  );
}

/// The app bar's way into Activity, after Immich's backup indicator: spinning while
/// work runs, a warning when files need attention, and paused while downloads are.
class _ActivityButton extends StatelessWidget {
  const _ActivityButton({required this.status, required this.onPressed});

  final StatusMessage status;
  final VoidCallback onPressed;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final working = status.indexing || status.downloadingPreviews;
    final icon = switch (status) {
      StatusMessage(downloadsPaused: true) => const Icon(Icons.pause_circle_outline),
      StatusMessage(storagePaused: true) => Icon(Icons.pause_circle_outline, color: colors.error),
      StatusMessage(problemFiles: > 0) ||
      StatusMessage(unlistedFolders: > 0) => Icon(Icons.cloud_sync_outlined, color: colors.error),
      _ => const Icon(Icons.cloud_sync_outlined),
    };
    return IconButton(
      tooltip: 'Activity',
      onPressed: onPressed,
      icon: Stack(
        alignment: Alignment.center,
        children: [
          icon,
          if (working) const SizedBox.square(dimension: 34, child: CircularProgressIndicator(strokeWidth: 2)),
        ],
      ),
    );
  }
}

class _EmptyLibrary extends StatelessWidget {
  const _EmptyLibrary({required this.onChoose});

  final VoidCallback onChoose;

  @override
  Widget build(BuildContext context) {
    return Card.outlined(
      child: Padding(
        padding: const EdgeInsets.all(24),
        child: Column(
          children: [
            const Icon(Icons.folder_open, size: 48),
            const SizedBox(height: 12),
            Text('Choose a photo folder', style: Theme.of(context).textTheme.titleMedium),
            const SizedBox(height: 8),
            const Text(
              'Pick a folder inside your encrypted Drive, through RSAF or with your rclone config. '
              'Light View only reads it and never changes your files.',
              textAlign: TextAlign.center,
            ),
            const SizedBox(height: 16),
            FilledButton.icon(
              onPressed: onChoose,
              icon: const Icon(Icons.create_new_folder_outlined),
              label: const Text('Choose folder'),
            ),
          ],
        ),
      ),
    );
  }
}

class _FolderCard extends StatelessWidget {
  const _FolderCard({
    required this.folder,
    required this.onRemove,
    required this.onRepick,
    required this.onResolveHeld,
  });

  final FolderMessage folder;
  final VoidCallback onRemove;

  /// Opens the picker so the user can choose this folder again and restore access.
  final VoidCallback onRepick;

  /// Answers the folder's held sweep: true hides the files the walk did not find.
  final void Function(bool hide) onResolveHeld;

  @override
  Widget build(BuildContext context) {
    final counts = [
      '${folder.presentFiles} files',
      if (folder.missingFiles > 0) '${folder.missingFiles} missing',
      if (folder.pendingMetadata > 0) '${folder.pendingMetadata} awaiting metadata',
      if (folder.unreadableFiles > 0) '${folder.unreadableFiles} unreadable',
    ].join(' · ');
    return Card(
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          ListTile(
            leading: const Icon(Icons.folder),
            title: Text(folder.displayName),
            subtitle: Text(counts),
            trailing: IconButton(tooltip: 'Remove folder', icon: const Icon(Icons.delete_outline), onPressed: onRemove),
          ),
          if (folder.needsRepick)
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 0, 16, 8),
              child: Row(
                children: [
                  const Expanded(child: Text('Light View can no longer read this folder.')),
                  TextButton(onPressed: onRepick, child: const Text('Grant access again')),
                ],
              ),
            ),
          // Held because a short listing reported as complete looks just like this.
          if (folder.heldMissing > 0)
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 0, 16, 8),
              child: Row(
                children: [
                  Expanded(child: Text('The last check did not find ${folder.heldMissing} files. Hide them?')),
                  TextButton(onPressed: () => onResolveHeld(false), child: const Text('Keep files')),
                  TextButton(onPressed: () => onResolveHeld(true), child: const Text('Approve')),
                ],
              ),
            ),
          if (folder.lastScan case final scan?)
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 0, 16, 16),
              child: ScanSummaryLine(scan: scan),
            ),
        ],
      ),
    );
  }
}

/// One-line outcome of the latest scan. Partial scans say plainly that nothing was
/// hidden, so a network drop never reads as photos having disappeared.
class ScanSummaryLine extends StatelessWidget {
  const ScanSummaryLine({super.key, required this.scan});

  final ScanMessage scan;

  @override
  Widget build(BuildContext context) {
    final colors = Theme.of(context).colorScheme;
    final when = formatMoment(context, scan.finishedAtMillis ?? scan.startedAtMillis);
    final changes = [
      if (scan.added > 0) '${scan.added} new',
      if (scan.changed > 0) '${scan.changed} changed',
      if (scan.moved > 0) '${scan.moved} moved',
      if (scan.reappeared > 0) '${scan.reappeared} back',
      if (scan.missing > 0) '${scan.missing} now missing',
    ];
    final (IconData icon, Color color, String text) = switch (scan.status) {
      ScanState.running when scan.waitingForSource => (
        Icons.cloud_off_outlined,
        colors.tertiary,
        'Listing paused: the cloud can’t be reached. It continues where it stopped '
            '(${scan.seen} files listed so far).',
      ),
      ScanState.running => (Icons.sync, colors.primary, 'Listing… ${scan.seen} files so far'),
      ScanState.complete => (
        Icons.check_circle_outline,
        colors.primary,
        'Indexed $when${changes.isEmpty ? ' · no changes' : ' · ${changes.join(', ')}'}',
      ),
      ScanState.incomplete => (
        Icons.warning_amber,
        colors.tertiary,
        'Partly indexed $when: some folders could not be read'
            '${scan.error == null ? '' : ' (${scan.error})'}. Nothing was marked missing.',
      ),
      ScanState.interrupted => (
        Icons.pause_circle_outline,
        colors.tertiary,
        'A listing started over a week ago was dropped $when; the next run starts afresh.',
      ),
      ScanState.failed => (
        Icons.error_outline,
        colors.error,
        'Indexing failed $when${scan.error == null ? '' : ': ${scan.error}'}',
      ),
    };
    return Row(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Icon(icon, size: 18, color: color),
        const SizedBox(width: 8),
        Expanded(child: Text(text)),
      ],
    );
  }
}

/// Shown while the user has paused background downloads (from a notification or
/// the switch below), with the way to resume them.
/// Background work paused itself because the phone is low on storage.
class _StorageLowCard extends StatelessWidget {
  const _StorageLowCard();

  @override
  Widget build(BuildContext context) => const Padding(
    padding: EdgeInsets.only(bottom: 16),
    child: Card(
      child: ListTile(
        leading: Icon(Icons.sd_card_alert_outlined),
        title: Text('Paused: phone storage is low'),
        subtitle: Text(
          'Downloads wait while less than 500 MB is free, and resume by themselves once there is room. '
          'Nothing already downloaded is removed.',
        ),
      ),
    ),
  );
}

class _PausedCard extends StatelessWidget {
  const _PausedCard({required this.until, required this.onResume});

  /// When the pause ends by itself; null when it lasts until resumed.
  final int? until;
  final VoidCallback onResume;

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.only(bottom: 16),
      child: Card(
        child: ListTile(
          leading: const Icon(Icons.pause_circle_outline),
          title: const Text('Background downloads are paused'),
          subtitle: Text(
            until == null
                ? 'Photo details and previews wait until you resume.'
                : 'Photo details and previews resume by themselves after ${formatMoment(context, until!)}.',
          ),
          trailing: TextButton(onPressed: onResume, child: const Text('Resume')),
        ),
      ),
    );
  }
}
