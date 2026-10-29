// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../engine/engine_api.g.dart';
import '../formatting.dart';
import '../lock/secure_screen.dart';
import 'activity_page.dart';
import 'add_folder.dart';
import 'background_work.dart';
import 'collections.dart';
import 'downloads_card.dart';
import 'problem_files.dart';

/// Collections (folders, favorites, archive, hidden), library folders and their
/// indexing state, the user's choices (app lock, export, import) and settings.
class LibraryPage extends StatelessWidget {
  const LibraryPage({super.key, required this.api, required this.statusStream, required this.secureScreen});

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;
  final SecureScreen secureScreen;

  static void _tell(BuildContext context, String message) =>
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(message)));

  Future<void> _addFolder(BuildContext context) => addFolder(context, api);

  Future<void> _confirmRemove(BuildContext context, FolderMessage folder) async {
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

  @override
  Widget build(BuildContext context) {
    return StreamBuilder<StatusMessage>(
      stream: statusStream,
      builder: (context, snapshot) {
        final status = snapshot.data;
        final hasFolders = status?.folders.isNotEmpty ?? false;
        return Scaffold(
          appBar: AppBar(
            title: const Text('Light View'),
            actions: [
              if (hasFolders)
                IconButton(
                  tooltip: 'Activity',
                  icon: const Icon(Icons.timeline),
                  onPressed: () => Navigator.of(context).push(
                    MaterialPageRoute<void>(
                      builder: (_) => ActivityPage(api: api, statusStream: statusStream),
                    ),
                  ),
                ),
              IconButton(
                tooltip: 'Index now',
                icon: const Icon(Icons.sync),
                onPressed: hasFolders && !status!.indexing ? api.indexNow : null,
              ),
            ],
            bottom: status?.indexing ?? false
                ? const PreferredSize(preferredSize: Size.fromHeight(4), child: LinearProgressIndicator())
                : null,
          ),
          floatingActionButton: hasFolders
              ? FloatingActionButton.extended(
                  // Tabs stay built side by side, so their buttons must not share the default hero tag.
                  heroTag: null,
                  onPressed: () => _addFolder(context),
                  icon: const Icon(Icons.create_new_folder_outlined),
                  label: const Text('Add folder'),
                )
              : null,
          body: switch (status) {
            null when snapshot.hasError => Center(child: Text('Engine unavailable: ${snapshot.error}')),
            null => const Center(child: CircularProgressIndicator()),
            final status => ListView(
              padding: const EdgeInsets.fromLTRB(16, 8, 16, 96),
              children: [
                if (hasFolders && status.downloadsPaused)
                  _PausedCard(until: status.pausedUntilMillis, onResume: () => api.setDownloadsPaused(false)),
                if (hasFolders) BackgroundWorkCard(api: api),
                if (hasFolders && status.problemFiles > 0)
                  ProblemFilesTile(api: api, statusStream: statusStream, count: status.problemFiles),
                if (hasFolders) ...[
                  CollectionsCard(api: api, statusStream: statusStream, secureScreen: secureScreen),
                  const SizedBox(height: 16),
                ],
                if (!hasFolders) _EmptyLibrary(onChoose: () => _addFolder(context)),
                for (final folder in status.folders)
                  _FolderCard(
                    folder: folder,
                    onRemove: () => _confirmRemove(context, folder),
                    onRepick: () => _addFolder(context),
                  ),
                const SizedBox(height: 16),
                DownloadsCard(api: api, status: status),
                const SizedBox(height: 16),
                ChoicesCard(api: api, status: status),
                const SizedBox(height: 16),
                const ListTile(
                  dense: true,
                  leading: Icon(Icons.info_outline),
                  title: Text('Place names from GeoNames (geonames.org), CC BY 4.0'),
                ),
              ],
            ),
          },
        );
      },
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
  const _FolderCard({required this.folder, required this.onRemove, required this.onRepick});

  final FolderMessage folder;
  final VoidCallback onRemove;

  /// Opens the picker so the user can choose this folder again and restore access.
  final VoidCallback onRepick;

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
