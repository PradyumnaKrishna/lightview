// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';

import '../browse/item_grid_page.dart';
import '../browse/selection.dart';
import '../engine/engine_api.g.dart';
import '../lock/secure_screen.dart';
import 'settings_page.dart';

/// The user's marks as pill buttons, as Immich's Library tab opens with: Favorites,
/// Archive, and Hidden (behind the device credential).
class MarkButtons extends StatelessWidget {
  const MarkButtons({super.key, required this.api, required this.statusStream, required this.secureScreen});

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;
  final SecureScreen secureScreen;

  void _push(BuildContext context, Widget page) =>
      Navigator.of(context).push(MaterialPageRoute<void>(builder: (_) => page));

  @override
  Widget build(BuildContext context) {
    final buttons = [
      (
        Icons.favorite_outline_rounded,
        'Favorites',
        () => _push(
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
      (
        Icons.archive_outlined,
        'Archive',
        () => _push(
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
      (
        Icons.visibility_off_outlined,
        'Hidden',
        () => _push(context, HiddenPage(api: api, statusStream: statusStream, secureScreen: secureScreen)),
      ),
    ];
    final colors = Theme.of(context).colorScheme;
    return Wrap(
      spacing: 8,
      runSpacing: 8,
      children: [
        for (final (icon, label, onTap) in buttons)
          FilledButton.icon(
            style: FilledButton.styleFrom(
              backgroundColor: colors.surfaceContainerHigh,
              foregroundColor: colors.onSurface,
              shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(25)),
            ),
            onPressed: onTap,
            icon: Icon(icon),
            label: Text(label),
          ),
      ],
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

/// Settings › Privacy and your choices: the app lock, and moving the user's choices
/// between installs.
class ChoicesSettings extends StatelessWidget {
  const ChoicesSettings({super.key, required this.api, required this.status});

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
    return Column(
      children: [
        const SettingGroupTitle(icon: Icons.lock_outline, title: 'Privacy'),
        SwitchListTile(
          title: const Text('App lock'),
          subtitle: const Text('Ask for your screen lock when opening the app'),
          value: status.appLock,
          onChanged: (on) async {
            // Turning it on proves the credential works, so the user cannot lock themselves out.
            if (on && await api.authenticate('Turn on the app lock') != AuthOutcome.passed) return;
            await api.setAppLock(on);
          },
        ),
        const SettingGroupTitle(
          icon: Icons.import_export_rounded,
          title: 'Your choices',
          subtitle: 'Favorites, archive, hidden and albums live only on this phone; export them to keep them safe.',
        ),
        ListTile(
          title: const Text('Export your choices'),
          subtitle: const Text(
            'Favorites, archive, hidden and albums, saved to Downloads/Light View on this phone. '
            'Keep it somewhere private: it lists your hidden items.',
          ),
          onTap: () => _export(context),
        ),
        ListTile(
          title: const Text('Import choices'),
          subtitle: const Text('Adds an export to what is here; nothing is removed'),
          onTap: () => _import(context),
        ),
      ],
    );
  }
}
