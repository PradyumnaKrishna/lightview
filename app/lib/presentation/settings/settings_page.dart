// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../l10n/l10n.dart';
import '../../providers/device_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/palette.dart';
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
          tooltip: l10n.settingsSendDiagnostics,
          onPressed: () async {
            final send = await confirm(
              context,
              title: l10n.settingsSendDiagnostics,
              message: l10n.settingsSendDiagnosticsMessage,
              action: l10n.settingsSendDiagnosticsAction,
            );
            if (send) await ref.read(deviceProvider.notifier).shareDiagnostics('');
          },
        ),
      ],
      body: ListView(
        padding: const EdgeInsets.symmetric(vertical: Space.s),
        children: [
          _LinkRow(
            icon: Icons.cloud_outlined,
            title: l10n.settingsBackupAndSync,
            onTap: () => open(Routes.settingsBackup),
          ),
          _LinkRow(icon: Icons.swap_vert, title: l10n.settingsDataAndBattery, onTap: () => open(Routes.settingsData)),
          _LinkRow(
            icon: Icons.pie_chart_outline,
            title: l10n.settingsStorage,
            onTap: () => open(Routes.settingsStorage),
          ),
          _LinkRow(
            icon: Icons.key_outlined,
            title: l10n.settingsGoogleClient,
            onTap: () => open(Routes.settingsGoogleClient),
          ),
          _LinkRow(
            icon: Icons.devices_outlined,
            title: l10n.settingsDevices,
            onTap: () => open(Routes.settingsDevices),
          ),
          _LinkRow(
            icon: Icons.auto_awesome_outlined,
            title: l10n.smartFeaturesTitle,
            onTap: () => open(Routes.settingsSmartFeatures),
          ),
          _LinkRow(icon: Icons.help_outline, title: l10n.settingsAbout, onTap: () => open(Routes.settingsAbout)),
        ],
      ),
    );
  }
}

class _LinkRow extends StatelessWidget {
  const _LinkRow({required this.icon, required this.title, required this.onTap});

  final IconData icon;
  final String title;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    return ListTile(
      contentPadding: const EdgeInsets.symmetric(horizontal: Space.xl, vertical: Space.xs),
      leading: Icon(icon, color: palette.text),
      minLeadingWidth: IconSizes.regular,
      horizontalTitleGap: Space.xl,
      title: Text(title, style: Theme.of(context).textTheme.bodyLarge?.copyWith(color: palette.text)),
      onTap: onTap,
    );
  }
}
