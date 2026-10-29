// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../engine/engine_api.g.dart';
import '../formatting.dart';
import '../lock/secure_screen.dart';
import 'add_folder.dart';
import 'background_work.dart';
import 'collections.dart';

/// Collections (folders, favorites, archive, hidden), library folders and their
/// indexing state, the user's choices (app lock, export, import) and settings.
class LibraryPage extends StatelessWidget {
  const LibraryPage({super.key, required this.api, required this.statusStream, required this.secureScreen});

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;
  final SecureScreen secureScreen;

  static const budgetChoicesGb = [2, 5, 10, 20, 50];

  static void _tell(BuildContext context, String message) =>
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(message)));

  Future<void> _addFolder(BuildContext context) => addFolder(context, api);

  Future<void> _setBudget(BuildContext context, int gb) async {
    if (await api.setDailyBudget(gb * 1000000000) == SetBudgetOutcome.invalidBudget && context.mounted) {
      _tell(context, 'Choose a budget above zero.');
    }
  }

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
                if (hasFolders && status.downloadsPaused) _PausedCard(onResume: () => api.setDownloadsPaused(false)),
                if (hasFolders) BackgroundWorkCard(api: api),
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
                _DailyIndexSettings(
                  status: status,
                  onWifiOnlyChanged: api.setWifiOnly,
                  onBudgetChanged: (gb) => _setBudget(context, gb),
                  onPausedChanged: api.setDownloadsPaused,
                ),
                if (hasFolders) ...[
                  const SizedBox(height: 16),
                  _PreviewSettings(status: status, onChargingOnlyChanged: api.setMastersWhileChargingOnly),
                ],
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
      ScanState.running => (Icons.sync, colors.primary, 'Indexing… ${scan.seen} files listed so far'),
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
        'Interrupted $when; the next run continues.',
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
  const _PausedCard({required this.onResume});

  final VoidCallback onResume;

  @override
  Widget build(BuildContext context) {
    return Padding(
      padding: const EdgeInsets.only(bottom: 16),
      child: Card(
        child: ListTile(
          leading: const Icon(Icons.pause_circle_outline),
          title: const Text('Background downloads are paused'),
          subtitle: const Text('Photo details and previews wait until you resume.'),
          trailing: TextButton(onPressed: onResume, child: const Text('Resume')),
        ),
      ),
    );
  }
}

/// Preview downloads: progress and whether they wait for charging.
class _PreviewSettings extends StatelessWidget {
  const _PreviewSettings({required this.status, required this.onChargingOnlyChanged});

  final StatusMessage status;
  final ValueChanged<bool> onChargingOnlyChanged;

  @override
  Widget build(BuildContext context) {
    final pending = status.folders.fold(0, (sum, f) => sum + f.pendingMasters);
    final paused = status.downloadsPaused;
    final state = switch ((pending, paused, status.downloadingPreviews)) {
      (0, _, _) => 'All previews downloaded',
      (_, true, _) => 'Paused · $pending to download',
      (_, _, true) => 'Downloading · $pending to go',
      _ => '$pending to download${status.mastersWhileChargingOnly ? ' while charging' : ''}',
    };
    return Card.outlined(
      child: Column(
        children: [
          ListTile(
            title: const Text('Previews'),
            subtitle: Text('$state\n${formatBytes(status.keptMasterBytes)} stored on this phone'),
            isThreeLine: true,
          ),
          SwitchListTile(
            title: const Text('Download previews only while charging'),
            subtitle: const Text('Photos on screen and opened photos are always fetched'),
            value: status.mastersWhileChargingOnly,
            onChanged: onChargingOnlyChanged,
          ),
        ],
      ),
    );
  }
}

class _DailyIndexSettings extends StatelessWidget {
  const _DailyIndexSettings({
    required this.status,
    required this.onWifiOnlyChanged,
    required this.onBudgetChanged,
    required this.onPausedChanged,
  });

  final StatusMessage status;
  final ValueChanged<bool> onWifiOnlyChanged;
  final ValueChanged<int> onBudgetChanged;
  final ValueChanged<bool> onPausedChanged;

  @override
  Widget build(BuildContext context) {
    final budgetGb = status.dailyBudgetBytes ~/ 1000000000;
    final choices = {...LibraryPage.budgetChoicesGb, budgetGb}.toList()..sort();
    final next = status.nextDailyRunAtMillis;
    return Card.outlined(
      child: Column(
        children: [
          ListTile(
            title: const Text('Daily index'),
            subtitle: Text(
              next == null
                  ? 'Not scheduled yet'
                  : 'Next run after ${formatMoment(context, next)}, when conditions allow',
            ),
          ),
          SwitchListTile(title: const Text('Only on Wi-Fi'), value: status.wifiOnly, onChanged: onWifiOnlyChanged),
          SwitchListTile(
            title: const Text('Pause background downloads'),
            subtitle: const Text('Photo details and previews; opening a photo still downloads it'),
            value: status.downloadsPaused,
            onChanged: onPausedChanged,
          ),
          ListTile(
            title: const Text('Daily download budget'),
            subtitle: Text(
              'Downloaded today: ${formatBytes(status.downloadedTodayBytes)} of ${formatBytes(status.dailyBudgetBytes)}',
            ),
            trailing: DropdownButton<int>(
              value: budgetGb,
              items: [for (final gb in choices) DropdownMenuItem(value: gb, child: Text('$gb GB'))],
              onChanged: (gb) => gb == null ? null : onBudgetChanged(gb),
            ),
          ),
        ],
      ),
    );
  }
}
