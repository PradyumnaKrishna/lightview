// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/link_row.dart';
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
        // Counts and states for asking for help; no photos or file names.
        IconButton(
          icon: const Icon(Icons.bug_report_outlined),
          tooltip: l10n.settingsShareDiagnostics,
          onPressed: () => ref.read(deviceClientProvider).shareDiagnostics(''),
        ),
      ],
      body: ListView(
        padding: const EdgeInsets.symmetric(vertical: Space.s),
        children: [
          LinkRow(
            icon: Icons.cloud_outlined,
            title: l10n.settingsBackupAndSync,
            onTap: () => open(Routes.settingsBackup),
          ),
          LinkRow(icon: Icons.swap_vert, title: l10n.settingsDataAndBattery, onTap: () => open(Routes.settingsData)),
          LinkRow(
            icon: Icons.pie_chart_outline,
            title: l10n.settingsStorage,
            onTap: () => open(Routes.settingsStorage),
          ),
          LinkRow(icon: Icons.devices_outlined, title: l10n.settingsDevices, onTap: () => open(Routes.settingsDevices)),
          LinkRow(
            icon: Icons.auto_awesome_outlined,
            title: l10n.smartFeaturesTitle,
            onTap: () => open(Routes.settingsSmartFeatures),
          ),
          LinkRow(icon: Icons.help_outline, title: l10n.settingsAbout, onTap: () => open(Routes.settingsAbout)),
        ],
      ),
    );
  }
}
