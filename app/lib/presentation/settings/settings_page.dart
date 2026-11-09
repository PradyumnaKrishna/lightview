// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:go_router/go_router.dart';

import '../../routing/routes.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'settings_strings.dart';

/// Settings, laid out as Signal's: one row per page, an icon and
/// a title alone: the library (what it fetches, previews, backup), the user's devices,
/// storage and background work, then About.
class SettingsPage extends StatelessWidget {
  const SettingsPage({super.key});

  @override
  Widget build(BuildContext context) {
    void open(String route) => context.push(route);
    return PageScaffold(
      title: 'Settings',
      body: ListView(
        padding: const EdgeInsets.symmetric(vertical: Space.s),
        children: [
          SettingsLink(
            icon: Icons.photo_library_outlined,
            title: SettingsStrings.library,
            onTap: () => open(Routes.settingsLibrary),
          ),
          SettingsLink(
            icon: Icons.devices_outlined,
            title: SettingsStrings.devices,
            onTap: () => open(Routes.settingsDevices),
          ),
          SettingsLink(
            icon: Icons.pie_chart_outline,
            title: SettingsStrings.storage,
            onTap: () => open(Routes.settingsStorage),
          ),
          SettingsLink(
            icon: Icons.battery_charging_full_outlined,
            title: SettingsStrings.background,
            onTap: () => open(Routes.settingsBackground),
          ),
          SettingsLink(icon: Icons.help_outline, title: SettingsStrings.about, onTap: () => open(Routes.settingsAbout)),
        ],
      ),
    );
  }
}

/// A row linking to a settings page, as Signal draws them: an icon and a title in the
/// text colour, roomy, with no card, boxed icon or subtitle.
class SettingsLink extends StatelessWidget {
  const SettingsLink({super.key, required this.icon, required this.title, required this.onTap});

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
