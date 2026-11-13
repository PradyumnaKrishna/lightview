// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:go_router/go_router.dart';

import '../../routing/routes.dart';
import '../../ui/components/link_row.dart';
import '../../ui/components/page_scaffold.dart';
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
          LinkRow(
            icon: Icons.photo_library_outlined,
            title: SettingsStrings.library,
            onTap: () => open(Routes.settingsLibrary),
          ),
          LinkRow(
            icon: Icons.devices_outlined,
            title: SettingsStrings.devices,
            onTap: () => open(Routes.settingsDevices),
          ),
          LinkRow(
            icon: Icons.pie_chart_outline,
            title: SettingsStrings.storage,
            onTap: () => open(Routes.settingsStorage),
          ),
          LinkRow(
            icon: Icons.battery_charging_full_outlined,
            title: SettingsStrings.background,
            onTap: () => open(Routes.settingsBackground),
          ),
          LinkRow(icon: Icons.help_outline, title: SettingsStrings.about, onTap: () => open(Routes.settingsAbout)),
        ],
      ),
    );
  }
}
