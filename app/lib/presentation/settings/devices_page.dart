// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/sync.dart';
import '../../l10n/l10n.dart';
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
import 'backup_text.dart';
import 'passphrase_flow.dart';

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
    final l10n = context.l10n;
    return PageScaffold(
      title: l10n.settingsDevices,
      body: AsyncBody(
        values: [devices],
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
                      l10n.settingsDevicesCouldntRemove(syncProblemText(l10n, problem ?? SyncProblem.unknown)),
                    (problem: final problem?, failed: false, id: _, kind: _, target: _, left: _) =>
                      l10n.settingsDevicesRemovingRetry(syncProblemText(l10n, problem)),
                    _? => l10n.settingsDevicesRemoving,
                    null when d.stale => l10n.settingsDevicesNotSeenSince(formatDay(l10n, d.lastSynced)),
                    null => l10n.settingsDevicesSeen(formatWhen(l10n, d.lastSynced)),
                  },
                  trailing: switch (removals[d.stream]) {
                    _ when d.thisDevice => Text(l10n.settingsDevicesThisDevice, style: context.textStyles.muted),
                    // Only once it failed for good: a removal under way already changed the key here.
                    final removal? when removal.failed => AppButton(
                      emphasis: ButtonEmphasis.plain,
                      onPressed: () => ref.read(syncClientProvider).cancelIntent(removal.id),
                      label: l10n.settingsDevicesCancel,
                    ),
                    null when d.stale => AppButton(
                      emphasis: ButtonEmphasis.plain,
                      onPressed: () => _remove(context, ref, d),
                      label: l10n.commonRemove,
                    ),
                    _ => null,
                  },
                ),
            ],
          ),
          DevicesNeedKey() => StateView.empty(
            icon: Icons.devices_outlined,
            title: l10n.settingsDevicesNeedKey,
            action: AppButton(
              emphasis: ButtonEmphasis.tonal,
              onPressed: () => context.push(Routes.settingsBackup),
              label: l10n.settingsDevicesOpenBackup,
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
    final l10n = context.l10n;
    if (!await confirm(
          context,
          title: l10n.settingsDevicesRemoveTitle(device.name),
          message: l10n.settingsDevicesRemoveMessage,
          action: l10n.commonRemove,
          destructive: true,
        ) ||
        !context.mounted ||
        !await unlocked(phone, l10n.settingsDevicesRemoveReason(device.name)) ||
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
          title: l10n.backupKeyNewTitle,
          message: l10n.settingsDevicesNewKeyMessage,
        );
      case RemoveDeviceFailed(:final problem):
        showToast(context, syncProblemText(l10n, problem), kind: ToastKind.error);
    }
  }
}
