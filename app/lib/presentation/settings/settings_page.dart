// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/link_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/tokens.dart';

/// Settings, laid out as Signal's: one row per page, an icon and
/// a title alone, with no state under them: Backup and sync, Data and battery, Storage,
/// Devices, Smart features, then About. Share diagnostics is the app bar's bug icon.
class SettingsPage extends ConsumerWidget {
  const SettingsPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    void open(String route) => context.push(route);
    return PageScaffold(
      title: 'Settings',
      actions: [
        // Counts and states for asking for help; no photos or file names.
        IconButton(
          icon: const Icon(Icons.bug_report_outlined),
          tooltip: 'Share diagnostics',
          onPressed: () => ref.read(deviceClientProvider).shareDiagnostics(''),
        ),
      ],
      body: ListView(
        padding: const EdgeInsets.symmetric(vertical: Space.s),
        children: [
          LinkRow(icon: Icons.cloud_outlined, title: 'Backup and sync', onTap: () => open(Routes.settingsBackup)),
          LinkRow(icon: Icons.swap_vert, title: 'Data and battery', onTap: () => open(Routes.settingsData)),
          LinkRow(icon: Icons.pie_chart_outline, title: 'Storage', onTap: () => open(Routes.settingsStorage)),
          LinkRow(icon: Icons.devices_outlined, title: 'Devices', onTap: () => open(Routes.settingsDevices)),
          LinkRow(
            icon: Icons.auto_awesome_outlined,
            title: 'Smart features',
            onTap: () => open(Routes.settingsSmartFeatures),
          ),
          LinkRow(icon: Icons.help_outline, title: 'About', onTap: () => open(Routes.settingsAbout)),
        ],
      ),
    );
  }
}
