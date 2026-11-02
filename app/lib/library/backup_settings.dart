// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';

import '../engine/engine_api.g.dart';
import '../formatting.dart';
import 'settings_page.dart';

/// Settings › App data: backing up the library (with or without its previews) or only
/// the user's choices, and restoring either. Everything is written to Downloads/Light View on
/// the phone, never to the cloud. Both exports and a full restore ask for the screen
/// lock first, as the files list hidden items.
class BackupSettings extends StatelessWidget {
  const BackupSettings({super.key, required this.api});

  final EngineHostApi api;

  /// Whether the user may go on: the credential passed, or the phone has no screen lock to ask for.
  Future<bool> _unlocked(String title) async => await api.authenticate(title) != AuthOutcome.failed;

  /// Backs up what the user picks from a sheet: the library, the library with its
  /// previews, or only their choices, each with its size.
  Future<void> _backUp(BuildContext context) async {
    final navigator = Navigator.of(context);
    final messenger = ScaffoldMessenger.of(context);
    void say(String text) => messenger.showSnackBar(SnackBar(content: Text(text)));
    if (!await _unlocked('Export app data')) return;
    final storage = await api.storage();
    if (!navigator.mounted) return;
    final library = storage.thumbnailBytes + storage.detailBytes + storage.catalogBytes + storage.otherBytes;
    final kind = await showModalBottomSheet<_Backup>(
      context: navigator.context,
      showDragHandle: true,
      builder: (context) => SafeArea(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            for (final (kind, title, size) in [
              (_Backup.library, 'Library', formatBytes(library)),
              (_Backup.withPreviews, 'Library and previews', formatBytes(library + storage.previewBytes)),
              (_Backup.choices, 'Choices only', 'Favorites, archive, hidden, albums'),
            ])
              ListTile(title: Text(title), subtitle: Text(size), onTap: () => Navigator.pop(context, kind)),
          ],
        ),
      ),
    );
    if (kind == null || !navigator.mounted) return;
    if (kind == _Backup.choices) {
      final result = await api.exportChoices();
      say(result.outcome == ExportOutcome.saved ? 'Saved to ${result.path}' : 'Could not back up: ${result.reason}');
      return;
    }
    final result = await showDialog<BackupMessage>(
      context: navigator.context,
      barrierDismissible: false,
      builder: (_) => _BackupProgressDialog(api: api, includePreviews: kind == _Backup.withPreviews),
    );
    if (result == null) return;
    say(result.outcome == ExportOutcome.saved ? 'Saved to ${result.path}' : 'Could not back up: ${result.reason}');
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
    if (confirmed != true || !await _unlocked('Restore app data') || !navigator.mounted) return;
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
            content: const Text('The app data is ready. Light View restarts to put it in place.'),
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
        const SettingNote(
          'The app\u2019s own data (the library, your choices and, if you like, previews) saved to a file in '
          'Downloads/Light View. Your photos are not copied: they stay in your cloud. Keep the files private: '
          'they list your hidden items.',
        ),
        ListTile(title: const Text('Export app data'), onTap: () => _backUp(context)),
        ListTile(
          title: const Text('Restore app data'),
          subtitle: const Text('From an exported file'),
          onTap: () => _restore(context),
        ),
      ],
    );
  }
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
      title: const Text('Exporting app data'),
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
    title: const Text('Restore this app data?'),
    content: Text(
      '${formatMoment(context, summary.createdAtMillis)} · ${formatBytes(summary.bytes)} · '
      '${summary.includesPreviews ? 'with previews' : 'without previews'}\n\n'
      'It replaces the library on this phone, and the app restarts. Your rclone config isn’t in backups.',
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

/// What an export holds, as offered in the Export app data sheet.
enum _Backup { library, withPreviews, choices }
