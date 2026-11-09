// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/sync.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/state_view.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../common_strings.dart';
import 'backup_strings.dart';
import 'settings_strings.dart';

/// Settings › Devices: every device that shares this Google
/// account's choices, as Drive lists them, with when each last updated and this phone
/// marked; or why they can't be listed.
class DevicesPage extends ConsumerWidget {
  const DevicesPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final devices = ref.watch(syncDevicesProvider);
    void retry() => ref.invalidate(syncDevicesProvider);
    return PageScaffold(
      title: SettingsStrings.devices,
      body: AsyncBody(
        values: [devices],
        errorTitle: CommonStrings.loadFailed,
        retryLabel: CommonStrings.tryAgain,
        onRetry: retry,
        builder: (context) => switch (devices.requireValue) {
          DevicesListed(:final devices) => ListView(
            padding: const EdgeInsets.symmetric(vertical: Space.s),
            children: [
              for (final d in devices)
                ListRow(
                  icon: Icons.smartphone_outlined,
                  title: d.name,
                  subtitle: BackupStrings.lastUpdated(d.lastSynced),
                  trailing: d.thisDevice
                      ? Text(BackupStrings.thisPhone, style: TextStyle(color: context.palette.muted))
                      : null,
                ),
            ],
          ),
          DevicesNoAccess() => StateView.empty(
            icon: Icons.devices_outlined,
            title: BackupStrings.noAccess,
            action: FilledButton.tonal(
              onPressed: () => context.push(Routes.settingsBackup),
              child: const Text(BackupStrings.openBackup),
            ),
          ),
          DevicesUnreachable(:final problem) => StateView.error(
            title: BackupStrings.syncProblem(problem),
            action: FilledButton(onPressed: retry, child: const Text(CommonStrings.tryAgain)),
          ),
        },
      ),
    );
  }
}
