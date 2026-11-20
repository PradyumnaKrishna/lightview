// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/library_status.dart';
import '../../domain/models/settings.dart';
import '../../domain/models/sync.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/progress_line.dart';
import '../../ui/components/switch_row.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'also_back_up_dialog.dart';
import 'backup_text.dart';
import 'drive_space_dialog.dart';
import 'file_backup.dart';
import 'recovery_key_group.dart';
import 'sync_flows.dart';

/// Settings › Library › Backup: albums and favorites the same on all the user's
/// devices through Google Drive, with its pushed status, Update now (with Cancel while a run
/// goes), what this device's backups include and a link to the backups in Drive; how much
/// space Light View's data takes in Drive, with the account's free space; backup files;
/// and the recovery key. Turning sync on, backing up and restoring ask for the credential
/// first, as they reach hidden items; a phone with no screen lock proceeds. Deleting Light
/// View's data in Drive (also offered when a passphrase asked for is forgotten) is the way
/// out when the passphrase is lost.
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

  /// Update now was tapped and the engine has not answered: no second run is asked for.
  bool _starting = false;

  @override
  Widget build(BuildContext context) {
    final backup = ref.read(backupClientProvider);
    final device = ref.read(deviceClientProvider);
    final folder = ref.watch(backupFolderProvider).value;
    // Watched so the Also back up dialog and the backup sheet have them at once.
    final sizes = ref.watch(backupSizesProvider).value;
    final status = ref.watch(syncStatusProvider).value;
    final settings = ref.watch(settingsProvider).value;
    final alsoBackUp = settings?.syncBackup;
    // Sync runs as stages of background work: the one running, and what they wait for.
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
      if (was == true && now == false) ref.invalidate(syncDriveDataProvider);
    });
    return PageScaffold(
      title: 'Backup',
      body: ListView(
        children: [
          const GroupTitle('On Drive', divider: false),
          SwitchRow(
            value: on,
            onChanged: status == null || _toggling || deleting != null ? null : _toggle,
            title: 'Back up to Drive',
            subtitle: 'Albums and favorites, the same on all your devices. Photos aren\'t uploaded.',
          ),
          if (on && status != null) ...[
            // One row: tapping updates, and its subtitle says when it last did, how a run goes or
            // why it waits. While paused it resumes instead: Update now would only wait too.
            ListRow(
              icon: paused
                  ? Icons.play_arrow
                  : status.problem == null || syncing
                  ? Icons.sync
                  : Icons.error_outline,
              title: paused ? 'Resume' : 'Update now',
              subtitle: _syncState(status, library, paused: paused),
              onTap: paused
                  ? () => ref.read(settingsClientProvider).updateSettings(const SetPause(Running()))
                  : !syncing && !_starting
                  ? _syncNow
                  : null,
              // While it runs, Cancel stops it; there is no pause, the next sync goes on from there.
              trailing: syncing
                  ? AppButton(
                      emphasis: ButtonEmphasis.plain,
                      onPressed: ref.read(syncClientProvider).cancelSync,
                      label: MaterialLocalizations.of(context).cancelButtonLabel,
                    )
                  : status.needsKey
                  ? AppButton(
                      emphasis: ButtonEmphasis.plain,
                      onPressed: () => _follow(joinLibrary(context, ref, askFirst: false)),
                      label: 'Enter key',
                    )
                  : null,
            ),
            // No end to show: what is left is counted afresh at every slice, in the subtitle.
            if (syncing)
              const Padding(
                padding: EdgeInsets.symmetric(horizontal: Space.l),
                child: ProgressLine(),
              ),
            if (alsoBackUp != null)
              ListRow(
                title: 'Includes',
                subtitle: backupLevelName(alsoBackUp),
                onTap: () => chooseAlsoBackUp(context, ref),
              ),
            ListRow(
              title: 'Backups in Drive',
              subtitle: _copies(settings?.backupEvery, ref.watch(syncCopiesProvider).value),
              onTap: () => context.push(Routes.settingsCopies),
            ),
          ],
          _driveSpace(ref.watch(driveSpaceProvider)),
          const GroupTitle('To a file'),
          ListRow(
            title: 'Save to a file…',
            subtitle: folder,
            onTap: sizes == null ? null : () => backUpToFile(context, device, backup, sizes),
          ),
          ListRow(title: 'Restore', onTap: () => restoreFromFile(context, device, backup)),
          const RecoveryKeyGroup(),
          if (deleting != null) ...[
            const Divider(height: Space.xxl),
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
          ]
          // Unless Drive is known to hold nothing: with no folder grant yet (a fresh install
          // whose recovery key is lost) it can't be known, and this is the way out.
          else if (ref.watch(syncDriveDataProvider).value != false) ...[
            const Divider(height: Space.xxl),
            ListRow(
              title: 'Delete Light View data in Drive',
              destructive: true,
              onTap: () => _follow(deleteDriveData(context, ref).then((deleted) => deleted ? false : null)),
            ),
          ],
          Padding(
            padding: const EdgeInsets.all(Space.l),
            child: Text(
              'Backups never hold photos, your sign-in or the crypt config.',
              style: context.textStyles.muted,
            ),
          ),
        ],
      ),
    );
  }

  /// One row: Light View's data in Drive and the account's free space; tapping shows what
  /// it holds. While Drive can't be asked, it says so.
  Widget _driveSpace(AsyncValue<DriveSpace?> asked) {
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
      onTap: space == null ? null : () => showDriveSpace(context, space),
    );
  }

  /// Under Backups in Drive: how often one is saved, and when the newest was.
  static String? _copies(BackupEvery? every, List<SyncCopy>? copies) {
    final latest = copies?.firstOrNull?.at;
    final parts = [if (every != null) backupEveryName(every), if (latest != null) 'latest ${formatWhen(latest)}'];
    return parts.isEmpty ? null : parts.join(' · ');
  }

  Future<void> _deleteNow() async {
    final outcome = await ref.read(syncClientProvider).deleteDriveData();
    if (outcome is DeleteDriveDataFailed && mounted) {
      showToast(context, syncProblemText(outcome.problem), kind: ToastKind.error);
    }
  }

  /// Cancels the deletion of Drive's data (intent [id]) once the user agrees. Backup stays off.
  Future<void> _stopDeleting(int id) async {
    if (!await confirm(
          context,
          title: 'Stop deleting?',
          message:
              'What\'s deleted stays deleted, and once deleting started your other devices '
              'stop backing up. Backup stays off here. To finish, delete again; to start '
              'afresh, turn backup on.',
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

  /// Asks for a run now; its progress then comes with the pushed status.
  Future<void> _syncNow() async {
    setState(() => _starting = true);
    try {
      await ref.read(syncClientProvider).syncNow();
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

/// Under Update now: paused; the sync stage running in the background ([library]) and what
/// is left of it; a problem only the user can fix; why sync's work waits; or when it last
/// finished.
String _syncState(SyncStatus s, LibraryStatus? library, {required bool paused}) {
  if (paused) return 'Paused';
  if (library?.running case final stage? when stage.isSync) return syncWorkText(stage, library!.runningLeft);
  if (s.problem case final problem? when problem.needsOwner) {
    return syncProblemText(problem, s.problemDevice);
  }
  final waiting = library?.stages.where((st) => st.stage.isSync && st.waiting != null).firstOrNull?.waiting;
  return switch ((waiting, s.problem, s.lastSynced)) {
    (final wait?, _, _) => stageWaitText(wait),
    (null, final problem?, _) => syncProblemText(problem, s.problemDevice),
    (null, null, final at?) => 'Last backed up ${formatWhen(at)}',
    (null, null, null) => 'Not backed up yet',
  };
}
