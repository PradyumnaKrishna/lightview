// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../engine/engine_api.g.dart';

/// Adds a library folder, through one of two doors: the system folder picker (RSAF),
/// or Light View's built-in rclone with an imported `rclone.conf`. Says how it went.
Future<void> addFolder(BuildContext context, EngineHostApi api) async {
  final via = await showModalBottomSheet<_Via>(
    context: context,
    builder: (context) => SafeArea(
      child: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          ListTile(
            leading: const Icon(Icons.folder_open),
            title: const Text('Choose with the folder picker'),
            subtitle: const Text('Through RSAF or another storage app'),
            onTap: () => Navigator.of(context).pop(_Via.picker),
          ),
          ListTile(
            leading: const Icon(Icons.vpn_key_outlined),
            title: const Text('Use an rclone config'),
            subtitle: const Text('A crypt remote over read-only Google Drive, read directly'),
            onTap: () => Navigator.of(context).pop(_Via.rclone),
          ),
        ],
      ),
    ),
  );
  if (via == null || !context.mounted) return;
  final outcome = via == _Via.picker ? await api.addFolder() : await _addRcloneFolder(context, api);
  final message = switch (outcome) {
    null || AddFolderOutcome.cancelled => null,
    AddFolderOutcome.added => 'Folder added; indexing has started.',
    AddFolderOutcome.alreadyAdded => 'That folder is already in your library; indexing it again.',
    AddFolderOutcome.permissionRejected => 'That folder cannot be opened for reading. Try choosing it again.',
    AddFolderOutcome.remoteUnusable => 'That remote is not in the imported config. Import the config again.',
    AddFolderOutcome.folderUnreadable =>
      'That folder could not be listed. Check its name and the connection, then try again.',
  };
  if (message != null && context.mounted) {
    ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(message)));
  }
}

enum _Via { picker, rclone }

/// Uses the imported config, or imports one, then asks which remote and folder to add.
Future<AddFolderOutcome?> _addRcloneFolder(BuildContext context, EngineHostApi api) async {
  var remotes = await api.rcloneRemotes();
  if (remotes.isEmpty) {
    final imported = await api.importRcloneConfig();
    if (!context.mounted) return null;
    switch (imported.outcome) {
      case RcloneImportOutcome.cancelled:
        return null;
      case RcloneImportOutcome.invalid || RcloneImportOutcome.unreadable:
        await showDialog<void>(
          context: context,
          builder: (context) => AlertDialog(
            title: const Text('This config cannot be used'),
            content: Text(imported.reason ?? ''),
            actions: [TextButton(onPressed: () => Navigator.of(context).pop(), child: const Text('OK'))],
          ),
        );
        return null;
      case RcloneImportOutcome.imported:
        remotes = imported.remotes;
    }
  }
  if (!context.mounted) return null;
  final choice = await showDialog<(String, String)>(
    context: context,
    builder: (context) => _RcloneFolderDialog(api: api, remotes: remotes),
  );
  if (choice == null) return null;
  return api.addRcloneFolder(choice.$1, choice.$2);
}

/// Which remote, and which folder inside it; offers to replace the imported config.
class _RcloneFolderDialog extends StatefulWidget {
  const _RcloneFolderDialog({required this.api, required this.remotes});

  final EngineHostApi api;
  final List<String> remotes;

  @override
  State<_RcloneFolderDialog> createState() => _RcloneFolderDialogState();
}

class _RcloneFolderDialogState extends State<_RcloneFolderDialog> {
  late List<String> _remotes = widget.remotes;
  late String _remote = _remotes.first;
  final _path = TextEditingController();

  @override
  void dispose() {
    _path.dispose();
    super.dispose();
  }

  Future<void> _replaceConfig() async {
    final imported = await widget.api.importRcloneConfig();
    if (!mounted || imported.outcome != RcloneImportOutcome.imported) return;
    setState(() {
      _remotes = imported.remotes;
      _remote = _remotes.first;
    });
  }

  @override
  Widget build(BuildContext context) {
    return AlertDialog(
      title: const Text('Folder from rclone'),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        children: [
          DropdownButtonFormField<String>(
            initialValue: _remote,
            decoration: const InputDecoration(labelText: 'Remote'),
            items: [for (final r in _remotes) DropdownMenuItem(value: r, child: Text(r))],
            onChanged: (r) => setState(() => _remote = r ?? _remote),
          ),
          const SizedBox(height: 12),
          TextField(
            controller: _path,
            decoration: const InputDecoration(labelText: 'Folder', hintText: 'Photos (empty for the whole remote)'),
          ),
          const SizedBox(height: 8),
          Align(
            alignment: Alignment.centerLeft,
            child: TextButton(onPressed: _replaceConfig, child: const Text('Import a different config')),
          ),
        ],
      ),
      actions: [
        TextButton(onPressed: () => Navigator.of(context).pop(), child: const Text('Cancel')),
        FilledButton(onPressed: () => Navigator.of(context).pop((_remote, _path.text)), child: const Text('Add')),
      ],
    );
  }
}
