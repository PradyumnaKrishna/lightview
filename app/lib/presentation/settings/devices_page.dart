// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/sync.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../common_strings.dart';
import 'backup_strings.dart';
import 'passphrase_flow.dart';
import 'settings_strings.dart';

/// A device unseen for months is only marked; nothing is removed on its own. Entries are
/// sealed in Drive, so nothing can be listed before the recovery key is entered here.
class DevicesPage extends ConsumerWidget {
  const DevicesPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final devices = ref.watch(syncDevicesProvider);
    final removals = {
      for (final i in ref.watch(syncStatusProvider).value?.intents ?? const <SyncIntent>[])
        if (i.kind == SyncIntentKind.remove && i.target != null) i.target!: i,
    };
    ref.listen(
      syncStatusProvider.select(
        (s) => [
          for (final i in s.value?.intents ?? const <SyncIntent>[])
            if (i.kind == SyncIntentKind.remove) i.id,
        ].join(','),
      ),
      (_, _) => ref.invalidate(syncDevicesProvider),
    );
    return PageScaffold(
      title: SettingsStrings.devices,
      body: AsyncBody(
        values: [devices],
        errorTitle: CommonStrings.loadFailed,
        retryLabel: CommonStrings.tryAgain,
        onRetry: () => ref.invalidate(syncDevicesProvider),
        builder: (context) => switch (devices.requireValue) {
          DevicesListed(:final devices) => ListView(
            padding: const EdgeInsets.symmetric(vertical: Space.s),
            children: [
              for (final d in devices)
                ListRow(
                  title: d.name,
                  subtitle: switch (removals[d.stream]) {
                    (failed: true, :final problem, id: _, kind: _, target: _, left: _) =>
                      'Couldn\'t remove · ${BackupStrings.syncProblem(problem ?? SyncProblem.unknown)}',
                    (problem: final problem?, failed: false, id: _, kind: _, target: _, left: _) =>
                      'Removing… ${BackupStrings.syncProblem(problem)} · trying again soon',
                    _? => 'Removing…',
                    null when d.stale => 'Not seen since ${formatDay(d.lastSynced)}',
                    null => 'Seen ${formatWhen(d.lastSynced)}',
                  },
                  trailing: switch (removals[d.stream]) {
                    _ when d.thisDevice => Text('This device', style: context.textStyles.muted),
                    // Only once it failed for good: a removal under way already changed the key here.
                    final removal? when removal.failed => AppButton(
                      emphasis: ButtonEmphasis.plain,
                      onPressed: () => ref.read(syncClientProvider).cancelIntent(removal.id),
                      label: 'Cancel',
                    ),
                    null when d.stale => AppButton(
                      emphasis: ButtonEmphasis.plain,
                      onPressed: () => _remove(context, ref, d),
                      label: 'Remove',
                    ),
                    _ => null,
                  },
                ),
            ],
          ),
          DevicesNeedKey() => StateView.empty(
            icon: Icons.devices_outlined,
            title: 'Enter your recovery key to see your devices.',
            action: AppButton(
              emphasis: ButtonEmphasis.tonal,
              onPressed: () => context.push(Routes.settingsBackup),
              label: 'Open Backup',
            ),
          ),
        },
      ),
    );
  }

  /// Removing a device draws a new recovery key, kept and shown at once. The credential comes
  /// right before, as this phone keeps a key's text only shortly after an unlock.
  Future<void> _remove(BuildContext context, WidgetRef ref, SyncDevice device) async {
    final phone = ref.read(deviceClientProvider);
    if (!await confirm(
          context,
          title: 'Remove ${device.name}?',
          message: 'Your recovery key changes, so it can\'t read anything new; your other devices take the new key. Its backups in Drive are deleted. Albums and favorites stay.',
          action: 'Remove',
          destructive: true,
        ) ||
        !context.mounted ||
        !await unlocked(phone, 'Remove ${device.name}') ||
        !context.mounted) {
      return;
    }
    final removed = await ref.read(syncClientProvider).removeDevice(device.stream);
    if (!context.mounted) return;
    ref
      ..invalidate(syncDevicesProvider)
      ..invalidate(passphraseStateProvider);
    switch (removed) {
      case DeviceRemoved():
        break;
      case DeviceRemovedNewKey(:final passphrase):
        await showPassphrase(
          context,
          device: phone,
          passphrase: passphrase,
          title: 'Your new recovery key',
          message: 'Save it somewhere safe. Your other devices get it on their own.',
        );
      case RemoveDeviceFailed(:final problem):
        showToast(context, BackupStrings.syncProblem(problem), kind: ToastKind.error);
    }
  }
}
