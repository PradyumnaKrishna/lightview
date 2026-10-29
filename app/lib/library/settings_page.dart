// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../engine/engine_api.g.dart';
import 'background_work.dart';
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
        'Downloads',
        'Pause, daily limit, mobile data, background work',
        () => _open(context, 'Downloads', (s) => [DownloadSettings(api: api, status: s)]),
      ),
      (
        Icons.photo_size_select_large,
        'Previews',
        'Which photos get a preview, and what it costs',
        () => _open(context, 'Previews', (s) => [PreviewSettings(api: api, status: s)]),
      ),
      (
        Icons.cleaning_services_outlined,
        'Storage',
        'Space on this phone, and the original cache',
        () => _open(context, 'Storage', (s) => [StorageSettings(api: api, status: s)]),
      ),
      (
        Icons.lock_outline,
        'Privacy and your choices',
        'App lock; export and import favorites, albums and hidden items',
        () => _open(context, 'Privacy and your choices', (s) => [ChoicesSettings(api: api, status: s)]),
      ),
      (
        Icons.battery_alert_outlined,
        'Background reliability',
        'What Android allows, how recent runs went, and diagnostics',
        () => Navigator.of(context).push(MaterialPageRoute<void>(builder: (_) => ReliabilityPage(api: api))),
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
          for (final (icon, title, subtitle, onTap) in sections)
            SectionCard(icon: icon, title: title, subtitle: subtitle, onTap: onTap),
        ],
      ),
    );
  }
}

/// A section on the Settings page or a link on the Library page, as Immich's settings cards: a rounded card with the
/// icon in a soft box and the title in the primary colour.
class SectionCard extends StatelessWidget {
  const SectionCard({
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
    final colors = theme.colorScheme;
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: 16, vertical: 4),
      child: Card(
        elevation: 0,
        margin: EdgeInsets.zero,
        clipBehavior: Clip.antiAlias,
        color: colors.surfaceContainer,
        shape: const RoundedRectangleBorder(borderRadius: BorderRadius.all(Radius.circular(16))),
        child: ListTile(
          contentPadding: const EdgeInsets.symmetric(horizontal: 16, vertical: 4),
          leading: Container(
            padding: const EdgeInsets.all(12),
            decoration: BoxDecoration(
              borderRadius: BorderRadius.circular(16),
              color: theme.brightness == Brightness.dark ? Colors.black26 : Colors.white.withAlpha(100),
            ),
            child: Icon(icon, color: colors.primary),
          ),
          title: Text(title, style: theme.textTheme.titleMedium?.copyWith(color: colors.primary)),
          subtitle: Text(subtitle, style: theme.textTheme.bodyMedium),
          trailing: trailing,
          onTap: onTap,
        ),
      ),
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

/// A group's heading inside a settings page, laid out as Immich's: an icon and title
/// in the accent colour, and under them, when given, what the group is for.
class SettingGroupTitle extends StatelessWidget {
  const SettingGroupTitle({super.key, required this.icon, required this.title, this.subtitle});

  final IconData icon;
  final String title;
  final String? subtitle;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final accent = theme.colorScheme.primary;
    final subtitle = this.subtitle;
    return Padding(
      padding: const EdgeInsets.fromLTRB(20, 20, 20, 8),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Icon(icon, size: 20, color: accent),
              const SizedBox(width: 8),
              Text(title, style: theme.textTheme.labelLarge?.copyWith(color: accent)),
            ],
          ),
          if (subtitle != null) ...[
            const SizedBox(height: 8),
            Text(
              subtitle,
              style: theme.textTheme.bodyMedium?.copyWith(color: theme.colorScheme.onSurface.withAlpha(200)),
            ),
          ],
        ],
      ),
    );
  }
}
