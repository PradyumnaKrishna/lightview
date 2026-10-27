// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';

import '../browse/folders_page.dart';
import '../browse/item_grid_page.dart';
import '../browse/selection.dart';
import '../engine/engine_api.g.dart';
import '../lock/secure_screen.dart';

/// Ways into the library besides the timeline: folders and the user's marks.
class CollectionsCard extends StatelessWidget {
  const CollectionsCard({super.key, required this.api, required this.statusStream, required this.secureScreen});

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;
  final SecureScreen secureScreen;

  void _push(BuildContext context, Widget page) =>
      Navigator.of(context).push(MaterialPageRoute<void>(builder: (_) => page));

  @override
  Widget build(BuildContext context) {
    return Card(
      child: Column(
        children: [
          ListTile(
            leading: const Icon(Icons.folder_outlined),
            title: const Text('Folders'),
            subtitle: const Text('As they are in the cloud'),
            onTap: () => _push(context, FoldersPage(api: api, statusStream: statusStream)),
          ),
          ListTile(
            leading: const Icon(Icons.favorite_border),
            title: const Text('Favorites'),
            onTap: () => _push(
              context,
              ItemGridPage(
                api: api,
                statusStream: statusStream,
                title: 'Favorites',
                load: () => api.markedItems(MarkKind.favorite),
                empty: 'No favorites yet. Tap the heart in the viewer, or select photos and choose Favorite.',
              ),
            ),
          ),
          ListTile(
            leading: const Icon(Icons.archive_outlined),
            title: const Text('Archive'),
            subtitle: const Text('Kept out of the timeline'),
            onTap: () => _push(
              context,
              ItemGridPage(
                api: api,
                statusStream: statusStream,
                title: 'Archive',
                load: () => api.markedItems(MarkKind.archived),
                scope: const ArchiveScope(),
                empty: 'Nothing archived. Archived photos leave the timeline but stay in folders, albums and search.',
              ),
            ),
          ),
          ListTile(
            leading: const Icon(Icons.lock_outline),
            title: const Text('Hidden'),
            subtitle: const Text('Only here, after your screen lock'),
            onTap: () => _push(context, HiddenPage(api: api, statusStream: statusStream, secureScreen: secureScreen)),
          ),
        ],
      ),
    );
  }
}

/// Hidden items, shown only after the device credential and kept out of screenshots
/// and the recent-apps preview while open.
class HiddenPage extends StatefulWidget {
  const HiddenPage({super.key, required this.api, required this.statusStream, required this.secureScreen});

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;
  final SecureScreen secureScreen;

  @override
  State<HiddenPage> createState() => _HiddenPageState();
}

class _HiddenPageState extends State<HiddenPage> {
  AuthOutcome? _outcome;

  @override
  void initState() {
    super.initState();
    widget.secureScreen.hold();
    unawaited(_ask());
  }

  @override
  void dispose() {
    widget.secureScreen.release();
    super.dispose();
  }

  Future<void> _ask() async {
    final outcome = await widget.api.authenticate('Show hidden items');
    if (mounted) setState(() => _outcome = outcome);
  }

  @override
  Widget build(BuildContext context) {
    return switch (_outcome) {
      AuthOutcome.passed => ItemGridPage(
        api: widget.api,
        statusStream: widget.statusStream,
        title: 'Hidden',
        load: () => widget.api.markedItems(MarkKind.hidden),
        scope: const HiddenScope(),
        empty: 'Nothing hidden. Hidden photos appear only here.',
      ),
      final outcome => Scaffold(
        appBar: AppBar(title: const Text('Hidden')),
        body: Center(
          child: Padding(
            padding: const EdgeInsets.all(32),
            child: switch (outcome) {
              null => const CircularProgressIndicator(),
              AuthOutcome.unavailable => const Text(
                'Hidden items need a screen lock. Set a PIN, pattern, password or fingerprint in Android settings.',
                textAlign: TextAlign.center,
              ),
              _ => FilledButton.icon(onPressed: _ask, icon: const Icon(Icons.fingerprint), label: const Text('Unlock')),
            },
          ),
        ),
      ),
    };
  }
}

/// The app lock, and moving the user's choices between installs.
class ChoicesCard extends StatelessWidget {
  const ChoicesCard({super.key, required this.api, required this.status});

  final EngineHostApi api;
  final StatusMessage status;

  Future<void> _export(BuildContext context) async {
    final messenger = ScaffoldMessenger.of(context);
    // The file lists hidden items, so it takes the same credential as the Hidden page.
    final auth = await api.authenticate('Export your choices');
    if (auth == AuthOutcome.failed) return;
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

  Future<void> _import(BuildContext context) async {
    final messenger = ScaffoldMessenger.of(context);
    final result = await api.importChoices();
    final message = switch (result.outcome) {
      ImportOutcome.cancelled => null,
      ImportOutcome.imported =>
        'Imported ${result.marksAdded} marks, ${result.albumsAdded} albums and ${result.albumItemsAdded} album items. '
            '${result.matched} files are in the library'
            '${result.waiting > 0 ? '; ${result.waiting} will attach as indexing finds them' : ''}.'
            '${result.skipped > 0 ? ' ${result.skipped} damaged entries were skipped.' : ''}',
      ImportOutcome.invalid => 'That is not a Light View export: ${result.reason}',
      ImportOutcome.unreadable => 'Could not read the file: ${result.reason}',
    };
    if (message != null) messenger.showSnackBar(SnackBar(content: Text(message)));
  }

  @override
  Widget build(BuildContext context) {
    return Card(
      child: Column(
        children: [
          SwitchListTile(
            secondary: const Icon(Icons.phonelink_lock_outlined),
            title: const Text('App lock'),
            subtitle: const Text('Ask for your screen lock when opening the app'),
            value: status.appLock,
            onChanged: (on) async {
              // Turning it on proves the credential works, so the user cannot lock themselves out.
              if (on && await api.authenticate('Turn on the app lock') != AuthOutcome.passed) return;
              await api.setAppLock(on);
            },
          ),
          ListTile(
            leading: const Icon(Icons.upload_file_outlined),
            title: const Text('Export your choices'),
            subtitle: const Text(
              'Favorites, archive, hidden and albums, saved to Downloads/Light View on this phone. '
              'Keep it somewhere private: it lists your hidden items.',
            ),
            onTap: () => _export(context),
          ),
          ListTile(
            leading: const Icon(Icons.download_outlined),
            title: const Text('Import choices'),
            subtitle: const Text('Adds an export to what is here; nothing is removed'),
            onTap: () => _import(context),
          ),
        ],
      ),
    );
  }
}
