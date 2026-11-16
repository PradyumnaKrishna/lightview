// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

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
/// offers to join it (the credential, the recovery key, then Includes). Joined, it waits
/// for the first sync to bring in the library's folders, then goes on to Cloud folders to
/// pick which this phone shows; with none, or not joined, to Add a folder. Every step can
/// be skipped, and sync stays off until joined here or turned on in Backup.
class FirstRunPage extends ConsumerStatefulWidget {
  const FirstRunPage({super.key});

  @override
  ConsumerState<FirstRunPage> createState() => _FirstRunPageState();
}

class _FirstRunPageState extends ConsumerState<FirstRunPage> {
  bool _looking = true;

  bool _joining = false;

  bool _gathering = false;

  /// The library's folders still come after this, in Cloud folders.
  static const _syncWait = Duration(seconds: 20);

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

  /// Joins the library's data, then asks what this device's backups include, then goes on to
  /// the folders; a step cancelled stays here, to try again or skip.
  Future<void> _join() async {
    setState(() => _joining = true);
    try {
      if (!await unlocked(ref.read(deviceClientProvider), 'Back up to Drive') || !mounted) return;
      // No "Forgot recovery key?" here: its way out deletes the library's data, which
      // belongs in Backup, not in a first run.
      if (await joinSync(context, ref, askFirst: false, offerForgot: false) != Joined.on || !mounted) return;
      await chooseAlsoBackUp(context, ref);
      if (!mounted) return;
      showToast(context, 'Backup is on');
      setState(() => _gathering = true);
      await _firstSync();
      final notShown = await ref.read(sourcesClientProvider).notShownFolders();
      if (!mounted) return;
      context.pushReplacement(notShown.isEmpty ? Routes.addFolder : Routes.cloudFolders);
    } catch (_) {
      // Back to the buttons rather than a spinner with no way on.
      if (mounted) setState(() => _gathering = false);
      rethrow;
    } finally {
      if (mounted) setState(() => _joining = false);
    }
  }

  Future<void> _firstSync() async {
    final done = Completer<void>();
    final listening = ref.listenManual(syncStatusProvider, (_, status) {
      final s = status.value;
      if (s != null && (s.lastSynced != null || s.problem != null) && !done.isCompleted) done.complete();
    }, fireImmediately: true);
    try {
      await done.future.timeout(_syncWait);
    } on TimeoutException {
      // Gone on without them: Cloud folders lists them once they come.
    } finally {
      listening.close();
    }
  }

  void _toFolders() => context.pushReplacement(Routes.addFolder);

  @override
  Widget build(BuildContext context) {
    // Watched so the Includes dialog has them at once.
    ref
      ..watch(settingsProvider)
      ..watch(backupSizesProvider);
    return PageScaffold(
      body: _looking
          ? const StateView.loading(title: 'Looking for your library')
          : _gathering
          ? const StateView.loading(title: 'Getting your folders')
          : StateView.empty(
              icon: Icons.cloud_done_outlined,
              title: 'Light View data found in Drive',
              message: 'Enter your recovery key to bring your albums and favorites here.',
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
