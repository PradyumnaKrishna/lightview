// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';

import '../albums/albums_page.dart';
import '../browse/folders_page.dart';
import '../browse/item_grid_page.dart';
import '../browse/selection.dart';
import '../common/nav_pill.dart';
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
        final bottom = NavPill.space + MediaQuery.paddingOf(context).bottom;
        return Scaffold(
          body: SafeArea(
            bottom: false,
            child: switch (status) {
              null when snapshot.hasError => Center(child: Text('Engine unavailable: ${snapshot.error}')),
              null => const Center(child: CircularProgressIndicator()),
              _ when !hasFolders => ListView(
                padding: EdgeInsets.fromLTRB(16, 0, 16, bottom),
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
                padding: EdgeInsets.only(top: 8, bottom: bottom),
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
                        if (!status.downloadsPaused && (status.indexing || status.downloadingPreviews))
                          _SyncingCard(
                            status: status,
                            onTap: () => _push(context, ActivityPage(api: api, statusStream: statusStream)),
                          ),
                        BackgroundWorkCard(api: api),
                      ],
                    ),
                  ),
                  const SizedBox(height: 8),
                  // The collections as one block of tiles.
                  TileGrid(items: _collections(context, status)),
                ],
              ),
            },
          ),
        );
      },
    );
  }

  /// The Library's destinations: the user's marks, the cloud's folders, what needs
  /// attention, and Settings. Hidden shows no count, as it shows nothing until unlocked.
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
        icon: Icons.photo_album_outlined,
        label: 'Albums',
        onTap: () => _push(context, AlbumsPage(api: api, statusStream: statusStream)),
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
      // Always there, so ignored issues stay reachable to stop ignoring them.
      GridTileItem(
        icon: Icons.report_outlined,
        label: 'Sync issues',
        detail: switch (problems) {
          0 => 'Nothing needs attention',
          _ when status.unlistedFolders > 0 => 'Folders and files',
          _ => 'Files',
        },
        badge: problems > 0 ? problems : null,
        onTap: () => _push(context, ProblemFilesPage(api: api, statusStream: statusStream)),
      ),
      GridTileItem(
        icon: Icons.settings_outlined,
        label: 'Settings',
        onTap: () => _push(context, SettingsPage(api: api, statusStream: statusStream)),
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
              tooltip: 'Activity',
              icon: status != null && (status.indexing || status.downloadingPreviews)
                  ? const SizedBox.square(dimension: 20, child: CircularProgressIndicator(strokeWidth: 2))
                  : const Icon(Icons.timeline_rounded),
              onPressed: () => Navigator.of(context).push(
                MaterialPageRoute<void>(
                  builder: (_) => ActivityPage(api: api, statusStream: statusStream),
                ),
              ),
            ),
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
              _RcloneConfigTile(api: api),
            ],
          ),
        },
      );
    },
  );
}

/// The imported rclone config, when there is one: which Google client each Drive remote
/// uses, read from the app's own copy, and a way to update it. Updating changes nothing
/// else: folders are tied to the remote's name and the decrypted file names, so the
/// library, previews and albums stay.
class _RcloneConfigTile extends StatefulWidget {
  const _RcloneConfigTile({required this.api});

  final EngineHostApi api;

  @override
  State<_RcloneConfigTile> createState() => _RcloneConfigTileState();
}

class _RcloneConfigTileState extends State<_RcloneConfigTile> {
  List<String>? _clients;

  @override
  void initState() {
    super.initState();
    unawaited(_load());
  }

  Future<void> _load() async {
    final (remotes, clients) = await (widget.api.rcloneRemotes(), widget.api.rcloneClients()).wait;
    if (mounted) setState(() => _clients = remotes.isEmpty ? null : clients);
  }

  Future<void> _update() async {
    final imported = await widget.api.importRcloneConfig();
    if (!mounted) return;
    if (await reportRcloneImport(context, imported)) await _load();
  }

  @override
  Widget build(BuildContext context) {
    final clients = _clients;
    if (clients == null) return const SizedBox.shrink();
    return Card.outlined(
      margin: const EdgeInsets.only(top: 8),
      child: ListTile(
        leading: const Icon(Icons.key_outlined),
        title: const Text('rclone config'),
        subtitle: Text(clients.isEmpty ? 'No Google Drive remote' : clients.join('\n')),
        trailing: TextButton(onPressed: _update, child: const Text('Update')),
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
/// Sync is running: what is left, and the way to Activity.
class _SyncingCard extends StatelessWidget {
  const _SyncingCard({required this.status, required this.onTap});

  final StatusMessage status;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final details = status.folders.fold(0, (sum, f) => sum + f.pendingMetadata);
    final previews = status.folders.fold(0, (sum, f) => sum + f.pendingMasters);
    final left = [if (details > 0) '$details details', if (previews > 0) '$previews previews'];
    return Padding(
      padding: const EdgeInsets.only(bottom: 16),
      child: Card(
        child: ListTile(
          leading: const SizedBox.square(dimension: 24, child: CircularProgressIndicator(strokeWidth: 2.5)),
          title: const Text('Syncing'),
          subtitle: Text(left.isEmpty ? 'Checking for new photos' : '${left.join(' · ')} left'),
          trailing: const Icon(Icons.chevron_right),
          onTap: onTap,
        ),
      ),
    );
  }
}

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
