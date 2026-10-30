// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';

import '../engine/engine_api.g.dart';
import '../formatting.dart';
import 'settings_page.dart';

/// Settings › Backup: exporting the user's choices, a full backup of the library on
/// this phone, and restoring either. Everything is written to Downloads/Light View on
/// the phone, never to the cloud. Both exports and a full restore ask for the screen
/// lock first, as the files list hidden items.
class BackupSettings extends StatelessWidget {
  const BackupSettings({super.key, required this.api});

  final EngineHostApi api;

  /// Whether the user may go on: the credential passed, or the phone has no screen lock to ask for.
  Future<bool> _unlocked(String title) async => await api.authenticate(title) != AuthOutcome.failed;

  Future<void> _exportChoices(BuildContext context) async {
    final messenger = ScaffoldMessenger.of(context);
    if (!await _unlocked('Export your choices')) return;
    final result = await api.exportChoices();
    messenger.showSnackBar(
      SnackBar(
        content: Text(
          result.outcome == ExportOutcome.saved
              ? 'Saved ${result.marks} marks and ${result.albums} albums to ${result.path}'
              : 'Could not export: ${result.reason}',
        ),
      ),
    );
  }

  Future<void> _exportFullBackup(BuildContext context) async {
    final navigator = Navigator.of(context);
    final messenger = ScaffoldMessenger.of(context);
    if (!await _unlocked('Export a full backup')) return;
    final storage = await api.storage();
    if (!navigator.mounted) return;
    final includePreviews = await showDialog<bool>(
      context: navigator.context,
      builder: (_) => _BackupOptionsDialog(previewBytes: storage.previewBytes),
    );
    if (includePreviews == null || !navigator.mounted) return;
    final result = await showDialog<BackupMessage>(
      context: navigator.context,
      barrierDismissible: false,
      builder: (_) => _BackupProgressDialog(api: api, includePreviews: includePreviews),
    );
    if (result == null) return;
    messenger.showSnackBar(
      SnackBar(
        content: Text(
          result.outcome == ExportOutcome.saved
              ? 'Backup saved to ${result.path}. Copy it off the phone to keep it safe.'
              : 'Could not make the backup: ${result.reason}',
        ),
      ),
    );
  }

  Future<void> _restore(BuildContext context) async {
    final navigator = Navigator.of(context);
    final messenger = ScaffoldMessenger.of(context);
    void say(String text) => messenger.showSnackBar(SnackBar(content: Text(text)));
    final picked = await api.pickRestore();
    switch (picked.outcome) {
      case RestoreOutcome.cancelled:
        return;
      case RestoreOutcome.choices:
        say(_importReport(picked.choices!));
        return;
      case RestoreOutcome.invalid:
        say('That is not a Light View backup: ${picked.reason}');
        return;
      case RestoreOutcome.unreadable:
        say('Could not read the file: ${picked.reason}');
        return;
      case RestoreOutcome.fullBackup:
        break;
    }
    if (!navigator.mounted) return;
    final confirmed = await showDialog<bool>(
      context: navigator.context,
      builder: (context) => _RestoreConfirmDialog(summary: picked.backup!),
    );
    if (confirmed != true || !await _unlocked('Restore a backup') || !navigator.mounted) return;
    final staged = await showDialog<RestoreStageMessage>(
      context: navigator.context,
      barrierDismissible: false,
      builder: (_) => _WhileDialog(text: 'Preparing the restore…', work: api.stageRestore),
    );
    switch (staged?.outcome) {
      case null:
        return;
      case RestoreStageOutcome.staged:
        if (!navigator.mounted) return;
        await showDialog<void>(
          context: navigator.context,
          barrierDismissible: false,
          builder: (context) => AlertDialog(
            title: const Text('Restart to finish'),
            content: const Text('The backup is ready. Light View restarts to put it in place.'),
            actions: [FilledButton(onPressed: api.restartApp, child: const Text('Restart'))],
          ),
        );
      case RestoreStageOutcome.nothingPicked:
        say('Pick the backup again');
      case RestoreStageOutcome.invalid:
        say('That backup cannot be restored: ${staged!.reason}');
      case RestoreStageOutcome.failed:
        say('Could not prepare the restore: ${staged!.reason}');
    }
  }

  /// What merging a choices export did.
  static String _importReport(ImportMessage result) => switch (result.outcome) {
    ImportOutcome.imported =>
      'Imported ${result.marksAdded} marks, ${result.albumsAdded} albums and ${result.albumItemsAdded} album items. '
          '${result.matched} files are in the library'
          '${result.waiting > 0 ? '; ${result.waiting} will attach as indexing finds them' : ''}.'
          '${result.skipped > 0 ? ' ${result.skipped} damaged entries were skipped.' : ''}',
    ImportOutcome.invalid => 'That is not a Light View export: ${result.reason}',
    ImportOutcome.unreadable => 'Could not read the file: ${result.reason}',
  };

  @override
  Widget build(BuildContext context) {
    return Column(
      children: [
        const SettingGroupTitle(
          title: 'Backup',
          subtitle:
              'Your library lives only on this phone. A backup is saved to Downloads/Light View; '
              'copy it somewhere private, as it lists your hidden items.',
        ),
        ListTile(
          title: const Text('Export your choices'),
          subtitle: const Text('Favorites, archive, hidden and albums, in a small file'),
          onTap: () => _exportChoices(context),
        ),
        ListTile(
          title: const Text('Export full backup'),
          subtitle: const Text(
            'Your choices, the catalog, photo details and thumbnails, so nothing has to be indexed or '
            'downloaded again',
          ),
          onTap: () => _exportFullBackup(context),
        ),
        ListTile(
          title: const Text('Restore from a backup'),
          subtitle: const Text('A choices export is added to what is here; a full backup replaces the library'),
          onTap: () => _restore(context),
        ),
      ],
    );
  }
}

/// Asks whether the backup includes previews, saying what they add; pops the answer.
class _BackupOptionsDialog extends StatefulWidget {
  const _BackupOptionsDialog({required this.previewBytes});

  final int previewBytes;

  @override
  State<_BackupOptionsDialog> createState() => _BackupOptionsDialogState();
}

class _BackupOptionsDialogState extends State<_BackupOptionsDialog> {
  var _includePreviews = false;

  @override
  Widget build(BuildContext context) => AlertDialog(
    title: const Text('Export full backup'),
    content: SwitchListTile(
      contentPadding: EdgeInsets.zero,
      title: const Text('Include previews'),
      subtitle: Text(
        'Adds ${formatBytes(widget.previewBytes)}. Without them, previews are downloaded again after a restore.',
      ),
      value: _includePreviews,
      onChanged: (on) => setState(() => _includePreviews = on),
    ),
    actions: [
      TextButton(onPressed: () => Navigator.pop(context), child: const Text('Cancel')),
      FilledButton(onPressed: () => Navigator.pop(context, _includePreviews), child: const Text('Export')),
    ],
  );
}

/// Writes the backup, showing how much is copied; pops the result when done.
class _BackupProgressDialog extends StatefulWidget {
  const _BackupProgressDialog({required this.api, required this.includePreviews});

  final EngineHostApi api;
  final bool includePreviews;

  @override
  State<_BackupProgressDialog> createState() => _BackupProgressDialogState();
}

class _BackupProgressDialogState extends State<_BackupProgressDialog> {
  BackupProgressMessage? _progress;
  late final Timer _poll;

  @override
  void initState() {
    super.initState();
    _poll = Timer.periodic(const Duration(milliseconds: 500), (_) async {
      final progress = await widget.api.backupProgress();
      if (mounted) setState(() => _progress = progress);
    });
    unawaited(
      widget.api.exportFullBackup(widget.includePreviews).then((result) {
        if (mounted) Navigator.pop(context, result);
      }),
    );
  }

  @override
  void dispose() {
    _poll.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final progress = _progress;
    final total = progress?.total ?? 0;
    return AlertDialog(
      title: const Text('Making a backup'),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          LinearProgressIndicator(value: total > 0 ? progress!.written / total : null),
          const SizedBox(height: 12),
          Text(
            total > 0
                ? '${formatBytes(progress!.written)} of ${formatBytes(total)}'
                : 'Copying the library’s databases…',
          ),
        ],
      ),
    );
  }
}

/// Describes a full backup and asks before it replaces the library; pops true to go on.
class _RestoreConfirmDialog extends StatelessWidget {
  const _RestoreConfirmDialog({required this.summary});

  final BackupSummaryMessage summary;

  @override
  Widget build(BuildContext context) => AlertDialog(
    title: const Text('Restore this backup?'),
    content: Text(
      'Made ${formatMoment(context, summary.createdAtMillis)}: ${summary.thumbnails} thumbnails, '
      '${summary.includesPreviews ? '${summary.previews} previews' : 'no previews (they are downloaded again)'}, '
      'about ${formatBytes(summary.bytes)} on this phone.\n\n'
      'This replaces the library on this phone: your choices, the catalog, photo details and previews. '
      'Light View restarts to finish. Afterwards, folders may need to be picked again, and the rclone '
      'config imported again: a backup never holds them.',
    ),
    actions: [
      TextButton(onPressed: () => Navigator.pop(context, false), child: const Text('Cancel')),
      FilledButton(onPressed: () => Navigator.pop(context, true), child: const Text('Restore')),
    ],
  );
}

/// Shows [text] with a spinner while [work] runs, then pops its result.
class _WhileDialog<T> extends StatefulWidget {
  const _WhileDialog({required this.text, required this.work});

  final String text;
  final Future<T> Function() work;

  @override
  State<_WhileDialog<T>> createState() => _WhileDialogState<T>();
}

class _WhileDialogState<T> extends State<_WhileDialog<T>> {
  @override
  void initState() {
    super.initState();
    unawaited(
      widget.work().then((result) {
        if (mounted) Navigator.pop(context, result);
      }),
    );
  }

  @override
  Widget build(BuildContext context) => AlertDialog(
    content: Row(
      children: [
        const CircularProgressIndicator(),
        const SizedBox(width: 24),
        Expanded(child: Text(widget.text)),
      ],
    ),
  );
}
