// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:go_router/go_router.dart';

import '../../routing/routes.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'settings_strings.dart';

/// Settings, laid out as Signal's: one row per page, an icon and
/// a title alone, grouped by what they are about: what the library fetches and keeps,
/// the user's data and background work, then About.
class SettingsPage extends StatelessWidget {
  const SettingsPage({super.key});

  @override
  Widget build(BuildContext context) {
    void open(String route) => context.push(route);
    return PageScaffold(
      title: SettingsStrings.title,
      body: ListView(
        padding: const EdgeInsets.symmetric(vertical: Space.s),
        children: [
          SettingsLink(icon: Icons.sync, title: SettingsStrings.sync, onTap: () => open(Routes.settingsSync)),
          SettingsLink(
            icon: Icons.image_outlined,
            title: SettingsStrings.previews,
            onTap: () => open(Routes.settingsPreviews),
          ),
          SettingsLink(
            icon: Icons.pie_chart_outline,
            title: SettingsStrings.storage,
            onTap: () => open(Routes.settingsStorage),
          ),
          const Divider(height: Space.l),
          SettingsLink(
            icon: Icons.settings_backup_restore,
            title: SettingsStrings.backup,
            onTap: () => open(Routes.settingsBackup),
          ),
          SettingsLink(
            icon: Icons.battery_charging_full_outlined,
            title: SettingsStrings.background,
            onTap: () => open(Routes.settingsBackground),
          ),
          const Divider(height: Space.l),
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
