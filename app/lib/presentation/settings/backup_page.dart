// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/library_status.dart';
import '../../domain/models/settings.dart';
import '../../domain/models/sync.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/list_row.dart';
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
    final backup = ref.read(backupClientProvider);
    final device = ref.read(deviceClientProvider);
    // Watched so the Backup dialog and the export sheet have them at once.
    final sizes = ref.watch(backupSizesProvider).value;
    final status = ref.watch(syncStatusProvider).value;
    final settings = ref.watch(settingsProvider).value;
    final level = settings?.syncBackup;
    final library = ref.watch(statusProvider).value;
    final paused = settings != null && settings.pause is! Running;
    final syncing = library?.running?.isSync ?? false;
    // Once the pushed status agrees, it alone decides again. Turned on and still joining in
    // the background (or waiting for the recovery key) shows as on.
    ref.listen(syncStatusProvider.select((s) => _switchedOn(s.value)), (_, on) {
      if (on == _switched) setState(() => _switched = null);
    });
    final on = _switched ?? _switchedOn(status) ?? false;
    final deleting = status?.intents.where((i) => i.kind == SyncIntentKind.deleteAll).firstOrNull;
    ref.listen(syncStatusProvider.select((s) => s.value?.intents.any((i) => i.kind == SyncIntentKind.deleteAll)), (
      was,
      now,
    ) {
      if (was == true && now == false) {
        ref
          ..invalidate(syncDriveDataProvider)
          ..invalidate(driveSpaceProvider);
      }
    });
    // Delete is offered unless one runs or Drive is known to hold nothing: with no folder
    // grant yet (a fresh install whose recovery key is lost) it can't be known, and this is
    // the way out.
    final canDelete = deleting == null && ref.watch(syncDriveDataProvider).value != false;
    return PageScaffold(
      title: 'Backup and sync',
      body: ListView(
        padding: const EdgeInsets.only(bottom: Space.xl),
        children: [
          SwitchRow(
            value: on,
            onChanged: status == null || _toggling || deleting != null ? null : _toggle,
            title: 'Sync collections',
            subtitle: 'Albums, favorites, archive and hidden, the same on all your devices',
          ),
          if (on && status != null) ...[
            _statusRow(status, library, paused: paused, syncing: syncing),
            // No end to show: what is left is counted afresh at every slice, in the subtitle.
            if (syncing)
              const Padding(
                padding: EdgeInsets.symmetric(horizontal: Space.l),
                child: ProgressLine(),
              ),
            if (level != null)
              ListRow(title: 'Backup', subtitle: backupChoiceName(level), onTap: () => chooseBackupLevel(context, ref)),
          ],
          _driveSpace(
            ref.watch(driveSpaceProvider),
            onDelete: canDelete
                ? () => _follow(deleteDriveData(context, ref).then((deleted) => deleted ? false : null))
                : null,
          ),
          if (deleting != null)
            ListRow(
              title: 'Deleting Light View data in Drive',
              subtitle: switch ((deleting.failed, deleting.problem)) {
                (true, final p) => 'Stopped · ${syncProblemText(p ?? SyncProblem.unknown)}',
                (false, final p?) => '${syncProblemText(p)} · trying again soon',
                (false, null) => switch (deleting.left) {
                  final left? => '${formatCount(left)} left',
                  null => 'Starting…',
                },
              },
              trailing: Row(
                mainAxisSize: MainAxisSize.min,
                children: [
                  if (deleting.problem != null)
                    AppButton(emphasis: ButtonEmphasis.plain, onPressed: _deleteNow, label: 'Try now'),
                  AppButton(
                    emphasis: ButtonEmphasis.plain,
                    onPressed: () => _stopDeleting(deleting.id),
                    label: MaterialLocalizations.of(context).cancelButtonLabel,
                  ),
                ],
              ),
            ),
          const Divider(height: Space.xxl),
          ListRow(
            title: 'Export backup to a file',
            onTap: sizes == null ? null : () => backUpToFile(context, device, backup, sizes),
          ),
          ListRow(title: 'Restore backup from a file', onTap: () => restoreFromFile(context, device, backup)),
          const RecoveryKeyGroup(),
        ],
      ),
    );
  }

  Widget _statusRow(SyncStatus status, LibraryStatus? library, {required bool paused, required bool syncing}) {
    final (title, detail) = _syncState(status, library, paused: paused);
    return ListRow(
      title: title,
      subtitle: detail,
      // Enter key shows whatever else does, beside Resume while paused: without the key
      // nothing syncs, resumed or not.
      trailing: switch ((paused, syncing, status.needsKey)) {
        (true, _, final needsKey) => Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            AppButton(
              emphasis: ButtonEmphasis.tonal,
              onPressed: () => ref.read(settingsClientProvider).updateSettings(const SetPause(Running())),
              label: 'Resume',
            ),
            if (needsKey) _enterKey(),
          ],
        ),
        (false, _, true) => _enterKey(),
        // There is no pause: the next sync goes on from where this one stopped.
        (false, true, false) => AppButton(
          emphasis: ButtonEmphasis.plain,
          onPressed: ref.read(syncClientProvider).cancelSync,
          label: MaterialLocalizations.of(context).cancelButtonLabel,
        ),
        (false, false, false) => AppButton(
          emphasis: ButtonEmphasis.tonal,
          onPressed: _starting ? null : _syncNow,
          label: 'Sync now',
        ),
      },
    );
  }

  Widget _enterKey() => AppButton(
    emphasis: ButtonEmphasis.tonal,
    onPressed: () => _follow(joinLibrary(context, ref, askFirst: false)),
    label: 'Enter key',
  );

  Widget _driveSpace(AsyncValue<DriveSpace?> asked, {VoidCallback? onDelete}) {
    final space = asked.value;
    return ListRow(
      title: 'Space in Drive',
      subtitle: switch (asked) {
        AsyncData(value: final s?) => [
          '${formatBytes(s.total)} used',
          if (s.free case final free?) '${formatBytes(free)} free',
        ].join(' · '),
        AsyncData() || AsyncError() => 'Can\'t tell now',
        _ => null,
      },
      // Still asking Drive, it takes no tap, so the dialog never says it can't tell when it soon
      // can. Unknown space still opens the dialog while Delete is offered: it is the way out.
      onTap: asked.isLoading || (space == null && onDelete == null)
          ? null
          : () => showDriveSpace(context, space, onDelete: onDelete),
    );
  }

  Future<void> _deleteNow() async {
    final outcome = await ref.read(syncClientProvider).deleteDriveData();
    if (outcome is DeleteDriveDataFailed && mounted) {
      showToast(context, syncProblemText(outcome.problem), kind: ToastKind.error);
    }
  }

  Future<void> _stopDeleting(int id) async {
    if (!await confirm(
          context,
          title: 'Stop deleting?',
          message:
              'What\'s deleted stays deleted, and once deleting started your other devices '
              'stop syncing. Sync stays off here. To finish, delete again; to start '
              'afresh, turn sync on.',
          action: 'Stop deleting',
        ) ||
        !mounted) {
      return;
    }
    await ref.read(syncClientProvider).cancelIntent(id);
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
      await ref.read(syncClientProvider).syncNow(onMobileData: onMobileData);
    } on PlatformException {
      if (mounted) showToast(context, 'Couldn\'t start now', kind: ToastKind.error);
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

/// Sync's status as a title and its detail: paused; the sync stage running in the
/// background ([library]) and what is left of it; a problem only the user can fix; why
/// sync's work waits; or when it last finished.
(String, String?) _syncState(SyncStatus s, LibraryStatus? library, {required bool paused}) {
  if (paused) return ('Paused', null);
  if (library?.running case final stage? when stage.isSync) {
    return ('Syncing…', syncWorkText(stage, library!.runningLeft));
  }
  if (s.problem case final problem? when problem.needsOwner) return (syncProblemText(problem, s.problemDevice), null);
  final waiting = library?.stages.where((st) => st.stage.isSync && st.waiting != null).firstOrNull?.waiting;
  return switch ((waiting, s.problem, s.lastSynced)) {
    (final wait?, _, _) => (stageWaitText(wait), null),
    (null, final problem?, _) => (syncProblemText(problem, s.problemDevice), null),
    (null, null, final at?) => ('Last synced', formatWhen(at)),
    (null, null, null) => ('Not synced yet', null),
  };
}
