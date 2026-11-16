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
import 'settings_strings.dart';

/// Settings › Devices: every device of the library, as each last said
/// when this phone synced, with when each was last seen and this phone marked. A device not
/// seen for months is marked, with Remove; nothing is removed on its own. Entries are
/// sealed in Drive, so before the recovery key is entered here there is nothing to list.
class DevicesPage extends ConsumerWidget {
  const DevicesPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final devices = ref.watch(syncDevicesProvider);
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
                  subtitle: d.stale ? 'Not seen since ${formatDay(d.lastSynced)}' : 'Seen ${formatWhen(d.lastSynced)}',
                  trailing: d.thisDevice
                      ? Text('This device', style: context.textStyles.muted)
                      : d.stale
                      ? AppButton(
                          emphasis: ButtonEmphasis.plain,
                          onPressed: () => _remove(context, ref, d),
                          label: 'Remove',
                        )
                      : null,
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

  /// Asks, then removes [device] from the library: its entry and copies in Drive go.
  Future<void> _remove(BuildContext context, WidgetRef ref, SyncDevice device) async {
    if (!await confirm(
          context,
          title: 'Remove ${device.name}?',
          message: 'Your recovery key changes, so it can\'t read anything new; your other devices take the new key. Its backups in Drive are deleted. Albums and favorites stay.',
          action: 'Remove',
          destructive: true,
        ) ||
        !context.mounted) {
      return;
    }
    final problem = await ref.read(syncClientProvider).removeDevice(device.stream);
    if (!context.mounted) return;
    ref.invalidate(syncDevicesProvider);
    if (problem != null) showToast(context, BackupStrings.syncProblem(problem), kind: ToastKind.error);
  }
}
