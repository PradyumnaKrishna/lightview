// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../l10n/l10n.dart';
import '../../providers/backup_providers.dart';
import '../../providers/device_providers.dart';
import '../../providers/folders_providers.dart';
import '../../providers/settings_providers.dart';
import '../../providers/sync_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/tokens.dart';
import '../settings/backup_level_dialog.dart';
import '../settings/sync_join.dart';

class FirstRunPage extends ConsumerStatefulWidget {
  const FirstRunPage({super.key});

  @override
  ConsumerState<FirstRunPage> createState() => _FirstRunPageState();
}

class _FirstRunPageState extends ConsumerState<FirstRunPage> {
  bool _looking = true;

  bool _joining = false;

  bool _gathering = false;

  static const _syncWait = Duration(seconds: 20);

  @override
  void initState() {
    super.initState();
    _look();
  }

  Future<void> _look() async {
    final found = await ref.read(syncStatusProvider.notifier).findDriveData();
    if (!mounted) return;
    switch (found) {
      case true:
        setState(() => _looking = false);
      case false:
        _toFolders();
      case null:
        showToast(context, context.l10n.onboardingCouldntReachDrive, kind: ToastKind.error);
        _toFolders();
    }
  }

  Future<void> _join() async {
    setState(() => _joining = true);
    final l10n = context.l10n;
    try {
      if (!await ref.read(deviceProvider.notifier).unlock(l10n.syncUnlockReason) || !mounted) return;
      // No "Forgot recovery key?" here: its way out deletes the library's data, which
      // belongs in Backup, not in a first run.
      if (await joinSync(context, ref, offerForgot: false) != Joined.on || !mounted) return;
      await chooseBackupLevel(context, ref, firstTime: true);
      if (!mounted) return;
      showToast(context, l10n.syncIsOn);
      setState(() => _gathering = true);
      await _firstSync();
      final notShown = await ref.read(libraryFoldersProvider.notifier).notShown();
      if (!mounted) return;
      context.pushReplacement(notShown.isEmpty ? Routes.addFolder() : Routes.cloudFolders);
    } catch (_) {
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

  void _toFolders() => context.pushReplacement(Routes.addFolder());

  @override
  Widget build(BuildContext context) {
    ref
      ..watch(settingsProvider)
      ..watch(backupSizesProvider);
    final l10n = context.l10n;
    return PageScaffold(
      body: _looking
          ? StateView.loading(title: l10n.onboardingLooking)
          : _gathering
          ? StateView.loading(title: l10n.onboardingGettingFolders)
          : StateView.empty(
              icon: Icons.cloud_done_outlined,
              title: l10n.onboardingFoundTitle,
              message: l10n.onboardingFoundMessage,
              action: Column(
                mainAxisSize: MainAxisSize.min,
                spacing: Space.s,
                children: [
                  AppButton(label: l10n.commonContinue, onPressed: _joining ? null : _join),
                  AppButton(
                    label: l10n.onboardingNotNow,
                    emphasis: ButtonEmphasis.plain,
                    onPressed: _joining ? null : _toFolders,
                  ),
                ],
              ),
            ),
    );
  }
}
