// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:package_info_plus/package_info_plus.dart';

import 'settings_page.dart';

/// Settings › About: what the app is, its version, who made it, its licence, and the
/// work it builds on.
class AboutPage extends StatelessWidget {
  const AboutPage({super.key});

  static const _name = 'Light View';
  static const _developer = 'Pradyumna Krishna';

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final muted = theme.textTheme.bodyMedium?.copyWith(color: theme.colorScheme.onSurfaceVariant);
    return Scaffold(
      appBar: AppBar(title: const Text('About')),
      body: ListView(
        padding: const EdgeInsets.only(bottom: 32),
        children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(16, 16, 16, 8),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(_name, style: theme.textTheme.headlineSmall),
                const SizedBox(height: 4),
                // The installed package's own version, so it always matches the build.
                FutureBuilder<PackageInfo>(
                  future: PackageInfo.fromPlatform(),
                  builder: (context, snapshot) => Text(switch (snapshot.data) {
                    null => ' ',
                    final info => 'Version ${info.version} (${info.buildNumber})',
                  }, style: muted),
                ),
                const SizedBox(height: 12),
                Text('A gallery built on your phone, for memories kept in the cloud.', style: muted),
              ],
            ),
          ),
          const ListTile(title: Text('Developed by'), subtitle: Text(_developer)),
          const ListTile(title: Text('Licence'), subtitle: Text('GNU GPL v3.0 or later')),
          const ListTile(
            title: Text('Your photos stay yours'),
            subtitle: Text('The cloud is only ever read. The catalog, previews, albums and search stay on this phone.'),
          ),
          const SettingGroupTitle(title: 'Built with'),
          const ListTile(
            title: Text('Immich'),
            subtitle: Text('Metadata rules, the timeline and viewer designs (AGPL 3.0)'),
          ),
          const ListTile(title: Text('rclone'), subtitle: Text('Reading the encrypted cloud library (MIT)')),
          const ListTile(title: Text('GeoNames'), subtitle: Text('Place names, from geonames.org (CC BY 4.0)')),
          const ListTile(title: Text('Flutter'), subtitle: Text('The app’s interface (BSD)')),
          ListTile(
            title: const Text('Open-source licences'),
            trailing: const Icon(Icons.chevron_right),
            onTap: () => showLicensePage(context: context, applicationName: _name),
          ),
        ],
      ),
    );
  }
}
