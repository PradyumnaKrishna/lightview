// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';

import '../browse/item_grid_page.dart';
import '../browse/selection.dart';
import '../engine/engine_api.g.dart';
import '../lock/secure_screen.dart';
import 'settings_page.dart';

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

/// Settings › Privacy: the app lock.
class PrivacySettings extends StatelessWidget {
  const PrivacySettings({super.key, required this.api, required this.status});

  final EngineHostApi api;
  final StatusMessage status;

  @override
  Widget build(BuildContext context) {
    return Column(
      children: [
        const SettingGroupTitle(title: 'Privacy'),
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
      ],
    );
  }
}
