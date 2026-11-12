// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/tokens.dart';
import '../settings/also_back_up_dialog.dart';
import '../settings/passphrase_flow.dart';
import '../settings/sync_join.dart';

/// The first run on a new device, right after signing in with no
/// library on the phone: looks in Drive for the library's sync data and, when it is there,
/// offers to join it (the credential, the recovery key, then Also back up) before Add a
/// folder. Without it, or when Drive can't be reached, it goes straight on to Add a folder.
/// Every step can be skipped, and sync stays off until joined here or turned on in Backup.
class FirstRunPage extends ConsumerStatefulWidget {
  const FirstRunPage({super.key});

  @override
  ConsumerState<FirstRunPage> createState() => _FirstRunPageState();
}

class _FirstRunPageState extends ConsumerState<FirstRunPage> {
  bool _looking = true;

  bool _joining = false;

  @override
  void initState() {
    super.initState();
    _look();
  }

  Future<void> _look() async {
    final found = await ref.read(syncClientProvider).findDriveData();
    if (!mounted) return;
    switch (found) {
      case true:
        setState(() => _looking = false);
      case false:
        _toFolders();
      case null:
        showToast(context, 'Couldn\'t reach Drive', kind: ToastKind.error);
        _toFolders();
    }
  }

  /// Joins the library's data, then asks what this device also backs up, then goes on to
  /// the folders; a step cancelled stays here, to try again or skip.
  Future<void> _join() async {
    setState(() => _joining = true);
    try {
      if (!await unlocked(ref.read(deviceClientProvider), 'Sync this device') || !mounted) return;
      // No "Forgot recovery key?" here: its way out deletes the library's data, which
      // belongs in Backup, not in a first run.
      if (await joinSync(context, ref, askFirst: false, offerForgot: false) != Joined.on || !mounted) return;
      await chooseAlsoBackUp(context, ref);
      if (!mounted) return;
      showToast(context, 'Sync is on');
      _toFolders();
    } finally {
      if (mounted) setState(() => _joining = false);
    }
  }

  void _toFolders() => context.pushReplacement(Routes.addFolder);

  @override
  Widget build(BuildContext context) {
    // Watched so the Also back up dialog has them at once.
    ref
      ..watch(settingsProvider)
      ..watch(backupSizesProvider);
    return PageScaffold(
      body: _looking
          ? const StateView.loading(title: 'Looking for your library')
          : StateView.empty(
              icon: Icons.cloud_done_outlined,
              title: 'Your library is in Drive',
              message: 'Enter your recovery key to bring back your favorites, albums and hidden items.',
              action: Column(
                mainAxisSize: MainAxisSize.min,
                spacing: Space.s,
                children: [
                  AppButton(label: 'Continue', onPressed: _joining ? null : _join),
                  AppButton(label: 'Not now', emphasis: ButtonEmphasis.plain, onPressed: _joining ? null : _toFolders),
                ],
              ),
            ),
    );
  }
}
