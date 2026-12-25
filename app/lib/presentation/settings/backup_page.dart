// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/library_status.dart';
import '../../domain/models/settings.dart';
import '../../domain/models/sync.dart';
import '../../l10n/l10n.dart';
import '../../providers/backup_providers.dart';
import '../../providers/engine_providers.dart';
import '../../providers/settings_providers.dart';
import '../../providers/sync_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_list.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/progress_line.dart';
import '../../ui/components/switch_row.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';
import '../ask_mobile_data.dart';
import 'backup_level_dialog.dart';
import 'backup_text.dart';
import 'drive_space_dialog.dart';
import 'file_backup.dart';
import 'recovery_key_group.dart';
import 'sync_flows.dart';

class BackupPage extends ConsumerStatefulWidget {
  const BackupPage({super.key});

  @override
  ConsumerState<BackupPage> createState() => _BackupPageState();
}

class _BackupPageState extends ConsumerState<BackupPage> {
  /// What the switch shows once turning on or off returned, until the pushed status
  /// agrees: turning on returns before the first sync, so the switch flips at once.
  bool? _switched;

  bool _toggling = false;

  bool _starting = false;

  @override
  Widget build(BuildContext context) {
    final sizes = ref.watch(backupSizesProvider).value;
    final status = ref.watch(syncStatusProvider).value;
    final settings = ref.watch(settingsProvider).value;
    final level = settings?.syncBackup;
    final library = ref.watch(statusProvider).value;
    final paused = settings != null && settings.pause is! Running;
    final syncing = library?.active.any((s) => s.isSync) ?? false;
    // Turned on and still joining (or waiting for the recovery key) shows as on.
    ref.listen(syncStatusProvider.select((s) => _switchedOn(s.value)), (_, on) {
      if (on == _switched) setState(() => _switched = null);
    });
    final on = _switched ?? _switchedOn(status) ?? false;
    final deleting = status?.intents.where((i) => i.kind == SyncIntentKind.deleteAll).firstOrNull;
    // Unknown with no folder grant yet (a fresh install whose recovery key is lost): Delete is
    // then the way out.
    final canDelete = deleting == null && ref.watch(syncDriveDataProvider).value != false;
    final l10n = context.l10n;
    return PageScaffold(
      title: l10n.settingsBackupAndSync,
      body: PageList(
        children: [
          SwitchRow(
            value: on,
            onChanged: status == null || _toggling || deleting != null ? null : _toggle,
            title: l10n.backupSyncCollections,
            subtitle: l10n.backupSyncCollectionsSubtitle,
          ),
          if (on && status != null) ...[
            _statusRow(status, library, paused: paused, syncing: syncing),
            if (syncing)
              const Padding(
                padding: EdgeInsets.symmetric(horizontal: Space.l),
                child: ProgressLine(),
              ),
            if (level != null)
              ListRow(
                title: l10n.backupTitle,
                subtitle: l10n.backupChoiceName(level.name),
                onTap: () => chooseBackupLevel(context, ref),
              ),
          ],
          if (deleting != null)
            ListRow(
              title: l10n.backupDeleting,
              subtitle: switch ((deleting.failed, deleting.problem)) {
                (true, final p) => l10n.backupDeletingStopped(syncProblemText(l10n, p ?? SyncProblem.unknown)),
                (false, final p?) => l10n.backupDeletingRetrying(syncProblemText(l10n, p)),
                (false, null) => switch (deleting.left) {
                  final left? => l10n.backupDeletingLeft(left),
                  null => l10n.backupDeletingStarting,
                },
              },
              trailing: Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  if (deleting.problem != null)
                    AppButton(emphasis: ButtonEmphasis.plain, onPressed: _deleteNow, label: l10n.backupTryNow),
                  AppButton(
                    emphasis: ButtonEmphasis.plain,
                    onPressed: () => _stopDeleting(deleting.id),
                    label: MaterialLocalizations.of(context).cancelButtonLabel,
                  ),
                ],
              ),
            )
          else
            _driveSpace(
              ref.watch(driveSpaceProvider),
              onDelete: canDelete
                  ? () => _follow(deleteDriveData(context, ref).then((deleted) => deleted ? false : null))
                  : null,
            ),
          const Divider(height: Space.xxl),
          ListRow(
            title: l10n.backupExportToFile,
            onTap: sizes == null ? null : () => backUpToFile(context, ref, sizes),
          ),
          ListRow(title: l10n.backupRestoreFromFile, onTap: () => restoreFromFile(context, ref)),
          const RecoveryKeyGroup(),
        ],
      ),
    );
  }

  Widget _statusRow(SyncStatus status, LibraryStatus? library, {required bool paused, required bool syncing}) {
    final (title, detail) = _syncState(context.l10n, status, library, paused: paused);
    // Enter key stands in for Sync now: without the key nothing syncs.
    final action = status.needsKey ? _enterKey() : (syncing ? _cancelSync() : _syncNowButton());
    return ListRow(
      title: title,
      subtitle: detail,
      // What the user starts runs through the pause, so Resume only joins the rest.
      trailing: paused
          ? Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                AppButton(
                  emphasis: ButtonEmphasis.tonal,
                  onPressed: () => ref.read(settingsProvider.notifier).change(const SetPause(Running())),
                  label: context.l10n.commonResume,
                ),
                action,
              ],
            )
          : action,
    );
  }

  Widget _cancelSync() => AppButton(
    emphasis: ButtonEmphasis.plain,
    onPressed: ref.read(syncStatusProvider.notifier).cancelSync,
    label: MaterialLocalizations.of(context).cancelButtonLabel,
  );

  Widget _syncNowButton() => AppButton(
    emphasis: ButtonEmphasis.tonal,
    onPressed: _starting ? null : _syncNow,
    label: context.l10n.backupSyncNow,
  );

  Widget _enterKey() => AppButton(
    emphasis: ButtonEmphasis.tonal,
    onPressed: () => _follow(joinLibrary(context, ref)),
    label: context.l10n.backupEnterKey,
  );

  Widget _driveSpace(AsyncValue<DriveSpace?> asked, {VoidCallback? onDelete}) {
    final space = asked.value;
    final l10n = context.l10n;
    return ListRow(
      title: l10n.backupSpaceInDrive,
      subtitle: switch (asked) {
        AsyncData(value: final s?) => switch (s.free) {
          final free? => l10n.backupSpaceUsedFree(formatBytes(l10n, s.total), formatBytes(l10n, free)),
          null => l10n.backupSpaceUsed(formatBytes(l10n, s.total)),
        },
        AsyncData() || AsyncError() => l10n.backupSpaceUnknown,
        _ => null,
      },
      // Unknown space still opens the dialog while Delete is offered: it is the way out.
      onTap: asked.isLoading || (space == null && onDelete == null)
          ? null
          : () => showDriveSpace(context, space, onDelete: onDelete),
    );
  }

  Future<void> _deleteNow() async {
    final outcome = await ref.read(syncStatusProvider.notifier).deleteDriveData();
    if (outcome is DeleteDriveDataFailed && mounted) {
      showToast(context, syncProblemText(context.l10n, outcome.problem), kind: ToastKind.error);
    }
  }

  Future<void> _stopDeleting(int id) async {
    if (!await confirm(
          context,
          title: context.l10n.backupStopDeletingTitle,
          message: context.l10n.backupStopDeletingMessage,
          action: context.l10n.backupStopDeletingAction,
        ) ||
        !mounted) {
      return;
    }
    await ref.read(syncStatusProvider.notifier).cancelIntent(id);
  }

  Future<void> _toggle(bool turnOn) async {
    setState(() => _toggling = true);
    try {
      await _follow(turnOn ? turnSyncOn(context, ref) : turnSyncOff(context, ref));
    } finally {
      if (mounted) setState(() => _toggling = false);
    }
  }

  Future<void> _syncNow() async {
    // Set before the question, so a second tap can't ask or start again.
    setState(() => _starting = true);
    try {
      final onMobileData = await askMobileData(context, ref, NowAction.sync);
      if (onMobileData == null || !mounted) return;
      await ref.read(syncStatusProvider.notifier).syncNow(onMobileData: onMobileData);
    } on PlatformException {
      if (mounted) showToast(context, context.l10n.backupCouldntStart, kind: ToastKind.error);
    } finally {
      if (mounted) setState(() => _starting = false);
    }
  }

  Future<void> _follow(Future<bool?> flow) async {
    final on = await flow;
    if (on != null && mounted) _show(on: on);
  }

  void _show({required bool on}) =>
      setState(() => _switched = _switchedOn(ref.read(syncStatusProvider).value) == on ? null : on);
}

bool? _switchedOn(SyncStatus? s) => s == null ? null : s.on || s.unlocking || s.needsKey;

(String, String?) _syncState(AppLocalizations l10n, SyncStatus s, LibraryStatus? library, {required bool paused}) {
  if (library?.active.where((st) => st.isSync).firstOrNull case final stage?) {
    return (l10n.backupSyncing, syncWorkText(l10n, stage, library!.leftOf(stage)));
  }
  if (paused) return (l10n.syncStatePaused, null);
  if (s.problem case final problem? when problem.needsOwner) {
    return (syncProblemText(l10n, problem, s.problemDevice), null);
  }
  final waiting = library?.stages.where((st) => st.stage.isSync && st.waiting != null).firstOrNull?.waiting;
  return switch ((waiting, s.problem, s.lastSynced)) {
    (final wait?, _, _) => (stageWaitText(l10n, wait), null),
    (null, final problem?, _) => (syncProblemText(l10n, problem, s.problemDevice), null),
    (null, null, final at?) => (l10n.backupLastSynced, formatWhen(l10n, at)),
    (null, null, null) => (l10n.backupNotSyncedYet, null),
  };
}
