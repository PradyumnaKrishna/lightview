// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../common/adaptive_columns.dart';
import '../engine/engine_api.g.dart';
import 'background_work.dart';
import 'backup_settings.dart';
import 'collections.dart';
import 'download_settings.dart';

/// Settings as Immich lays them out: a list of sections, each opening a page of its
/// own whose groups start with a [SettingGroupTitle].
class SettingsPage extends StatelessWidget {
  const SettingsPage({super.key, required this.api, required this.statusStream});

  final EngineHostApi api;
  final Stream<StatusMessage> statusStream;

  void _open(BuildContext context, String title, List<Widget> Function(StatusMessage) children) => Navigator.of(context)
      .push(
        MaterialPageRoute<void>(
          builder: (_) => _SettingsSubPage(title: title, statusStream: statusStream, children: children),
        ),
      );

  @override
  Widget build(BuildContext context) {
    final sections = [
      (
        Icons.cloud_download_outlined,
        'Sync',
        'Check for new photos, pause, daily limit, mobile data',
        () => _open(context, 'Sync', (s) => [DownloadSettings(api: api, status: s)]),
      ),
      (
        Icons.photo_size_select_large,
        'Previews',
        'Which photos get a preview, and what it costs',
        () => _open(context, 'Previews', (s) => [PreviewSettings(api: api, status: s)]),
      ),
      (
        Icons.pie_chart_outline_rounded,
        'Storage',
        'Space on this phone, and the original cache',
        () => _open(context, 'Storage', (s) => [StorageSettings(api: api, status: s)]),
      ),
      (
        Icons.lock_outline,
        'Privacy',
        'App lock',
        () => _open(context, 'Privacy', (s) => [PrivacySettings(api: api, status: s)]),
      ),
      (
        Icons.backup_outlined,
        'Backup',
        'Export your choices or the whole library, and restore them',
        () => _open(context, 'Backup', (_) => [BackupSettings(api: api)]),
      ),
      (
        Icons.battery_alert_outlined,
        'Background',
        'Previews while charging, working with the app closed, what Android allows, diagnostics',
        () => Navigator.of(context).push(
          MaterialPageRoute<void>(
            builder: (_) => ReliabilityPage(api: api, statusStream: statusStream),
          ),
        ),
      ),
      (
        Icons.info_outline,
        'About',
        'Credits',
        () => _open(
          context,
          'About',
          (_) => const [
            ListTile(
              leading: Icon(Icons.place_outlined),
              title: Text('Place names'),
              subtitle: Text('From GeoNames (geonames.org), CC BY 4.0'),
            ),
          ],
        ),
      ),
    ];
    return Scaffold(
      appBar: AppBar(title: const Text('Settings')),
      body: ListView(
        padding: const EdgeInsets.symmetric(vertical: 8),
        children: [
          // One list on a phone, two columns on a tablet.
          AdaptiveColumns(
            children: [
              for (final (icon, title, subtitle, onTap) in sections)
                SettingRow(icon: icon, title: title, subtitle: subtitle, onTap: onTap),
            ],
          ),
        ],
      ),
    );
  }
}

/// A section on the Settings page or a link on the Library page, as Signal lays its
/// settings out: a plain row with a quiet icon, the title, and a line under it; no
/// card or boxed icon.
class SettingRow extends StatelessWidget {
  const SettingRow({
    super.key,
    required this.icon,
    required this.title,
    required this.subtitle,
    required this.onTap,
    this.trailing,
  });

  final IconData icon;
  final String title;
  final String subtitle;
  final VoidCallback onTap;

  /// Shown at the end, e.g. a count badge.
  final Widget? trailing;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return ListTile(
      contentPadding: const EdgeInsets.symmetric(horizontal: 24, vertical: 2),
      leading: Icon(icon, color: theme.colorScheme.onSurfaceVariant),
      minLeadingWidth: 24,
      horizontalTitleGap: 20,
      title: Text(title, style: theme.textTheme.bodyLarge),
      subtitle: Text(subtitle, style: theme.textTheme.bodyMedium?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
      trailing: trailing,
      onTap: onTap,
    );
  }
}

/// A settings section's page, rebuilt from the live status.
class _SettingsSubPage extends StatelessWidget {
  const _SettingsSubPage({required this.title, required this.statusStream, required this.children});

  final String title;
  final Stream<StatusMessage> statusStream;
  final List<Widget> Function(StatusMessage) children;

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: Text(title)),
    body: StreamBuilder<StatusMessage>(
      stream: statusStream,
      builder: (context, snapshot) => switch (snapshot.data) {
        null => const Center(child: CircularProgressIndicator()),
        final status => settingsTileTheme(
          context,
          ListView(padding: const EdgeInsets.only(top: 8, bottom: 32), children: children(status)),
        ),
      },
    ),
  );
}

/// Settings rows as Immich's: 20 px in from the edges, a medium-weight title over a
/// muted subtitle. Applied once around a settings page, so its list tiles, switches and
/// radios all match without styling each.
Widget settingsTileTheme(BuildContext context, Widget child) {
  final theme = Theme.of(context);
  return ListTileTheme(
    data: ListTileThemeData(
      contentPadding: const EdgeInsets.symmetric(horizontal: 20),
      titleTextStyle: theme.textTheme.bodyLarge?.copyWith(fontWeight: FontWeight.w500, height: 1.5),
      subtitleTextStyle: theme.textTheme.bodyMedium?.copyWith(color: theme.colorScheme.onSurfaceVariant),
    ),
    child: child,
  );
}

/// A group's heading inside a settings page, as Signal's: its title in the accent
/// colour, without an icon, and under it, when given, what the group is for.
class SettingGroupTitle extends StatelessWidget {
  const SettingGroupTitle({super.key, required this.title, this.subtitle});

  final String title;
  final String? subtitle;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final subtitle = this.subtitle;
    return Padding(
      padding: const EdgeInsets.fromLTRB(20, 24, 20, 8),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(title, style: theme.textTheme.titleSmall?.copyWith(color: theme.colorScheme.primary)),
          if (subtitle != null) ...[
            const SizedBox(height: 6),
            Text(subtitle, style: theme.textTheme.bodyMedium?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
          ],
        ],
      ),
    );
  }
}
