// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../l10n/l10n.dart';
import '../../providers/device_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/tokens.dart';

class SettingsPage extends ConsumerWidget {
  const SettingsPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    void open(String route) => context.push(route);
    final l10n = context.l10n;
    return PageScaffold(
      title: l10n.settingsTitle,
      actions: [
        IconButton(
          icon: const Icon(Icons.bug_report_outlined),
          tooltip: l10n.settingsShareDiagnostics,
          onPressed: () => ref.read(deviceProvider.notifier).shareDiagnostics(''),
        ),
      ],
      body: ListView(
        padding: Insets.list,
        children: [
          ListRow(
            chevron: true,
            icon: Icons.cloud_outlined,
            title: l10n.settingsBackupAndSync,
            onTap: () => open(Routes.settingsBackup),
          ),
          ListRow(
            chevron: true,
            icon: Icons.swap_vert,
            title: l10n.settingsDataAndBattery,
            onTap: () => open(Routes.settingsData),
          ),
          ListRow(
            chevron: true,
            icon: Icons.pie_chart_outline,
            title: l10n.settingsStorage,
            onTap: () => open(Routes.settingsStorage),
          ),
          ListRow(
            chevron: true,
            icon: Icons.devices_outlined,
            title: l10n.settingsDevices,
            onTap: () => open(Routes.settingsDevices),
          ),
          ListRow(
            chevron: true,
            icon: Icons.auto_awesome_outlined,
            title: l10n.smartFeaturesTitle,
            onTap: () => open(Routes.settingsSmartFeatures),
          ),
          ListRow(
            chevron: true,
            icon: Icons.help_outline,
            title: l10n.settingsAbout,
            onTap: () => open(Routes.settingsAbout),
          ),
        ],
      ),
    );
  }
}
