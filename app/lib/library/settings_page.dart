// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../common/adaptive_columns.dart';
import '../engine/engine_api.g.dart';
import 'about_page.dart';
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
    // In order: what the library fetches and keeps; the user's privacy and backups;
    // work in the background; about. Rows are an icon and a title alone.
    final rows = [
      SettingRow(
        icon: Icons.sync_rounded,
        title: 'Sync',
        onTap: () => _open(context, 'Sync', (s) => [DownloadSettings(api: api, status: s, statusStream: statusStream)]),
      ),
      SettingRow(
        icon: Icons.image_outlined,
        title: 'Previews',
        onTap: () => _open(context, 'Previews', (s) => [PreviewSettings(api: api, status: s)]),
      ),
      SettingRow(
        icon: Icons.pie_chart_outline_rounded,
        title: 'Storage',
        onTap: () => _open(context, 'Storage', (s) => [StorageSettings(api: api, status: s)]),
      ),
      SettingRow(
        icon: Icons.lock_outline_rounded,
        title: 'Privacy',
        onTap: () => _open(context, 'Privacy', (s) => [PrivacySettings(api: api, status: s)]),
      ),
      SettingRow(
        icon: Icons.history_rounded,
        title: 'App data',
        onTap: () => _open(context, 'App data', (_) => [BackupSettings(api: api)]),
      ),
      SettingRow(
        icon: Icons.battery_charging_full_rounded,
        title: 'Background',
        onTap: () => Navigator.of(context).push(
          MaterialPageRoute<void>(
            builder: (_) => ReliabilityPage(api: api, statusStream: statusStream),
          ),
        ),
      ),
      SettingRow(
        icon: Icons.help_outline_rounded,
        title: 'About',
        onTap: () => Navigator.of(context).push(MaterialPageRoute<void>(builder: (_) => const AboutPage())),
      ),
    ];
    return Scaffold(
      appBar: AppBar(title: const Text('Settings')),
      body: ListView(
        padding: const EdgeInsets.symmetric(vertical: 8),
        children: [
          // One list on a phone, two columns on a tablet.
          AdaptiveColumns(children: rows),
        ],
      ),
    );
  }
}

/// A row linking to a settings page, as Signal lays its settings out: an icon and a
/// title in the text colour, a line under it only when it helps; no card or boxed icon.
class SettingRow extends StatelessWidget {
  const SettingRow({
    super.key,
    required this.icon,
    required this.title,
    this.subtitle,
    required this.onTap,
    this.trailing,
  });

  final IconData icon;
  final String title;

  /// A line under the title; Signal's top-level rows have none.
  final String? subtitle;
  final VoidCallback onTap;

  /// Shown at the end, e.g. a count badge.
  final Widget? trailing;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final subtitle = this.subtitle;
    return ListTile(
      contentPadding: const EdgeInsets.symmetric(horizontal: 24, vertical: 6),
      leading: Icon(icon, color: theme.colorScheme.onSurface),
      minLeadingWidth: 24,
      horizontalTitleGap: 28,
      title: Text(title, style: theme.textTheme.bodyLarge),
      subtitle: subtitle == null
          ? null
          : Text(subtitle, style: theme.textTheme.bodyMedium?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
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

/// How far the rows around [context] are inset from the edge (their list tile
/// theme's, else Flutter's 16), so headings and notes line up with them on any page.
double rowInset(BuildContext context) =>
    ListTileTheme.of(context).contentPadding?.resolve(Directionality.of(context)).left ?? 16;

/// A short note at the top of a settings page saying what it is for, in the muted
/// text colour, as Signal opens some pages.
class SettingNote extends StatelessWidget {
  const SettingNote(this.text, {super.key});

  final String text;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final inset = rowInset(context);
    return Padding(
      padding: EdgeInsets.fromLTRB(inset, 16, inset, 8),
      child: Text(text, style: theme.textTheme.bodyMedium?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
    );
  }
}

/// A group's heading inside a settings page, as Signal's: a full-width divider from
/// the group before, then the title in bold in the text colour, and under it, when
/// given, what the group is for.
class SettingGroupTitle extends StatelessWidget {
  const SettingGroupTitle({super.key, required this.title, this.subtitle, this.divider = true});

  final String title;
  final String? subtitle;

  /// Draws the divider above; off for a page's first group, which follows nothing.
  final bool divider;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final subtitle = this.subtitle;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        if (divider) const Divider(height: 32),
        Padding(
          padding: EdgeInsets.fromLTRB(rowInset(context), divider ? 4 : 16, rowInset(context), 8),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(title, style: theme.textTheme.titleMedium?.copyWith(fontWeight: FontWeight.w600)),
              if (subtitle != null) ...[
                const SizedBox(height: 6),
                Text(subtitle, style: theme.textTheme.bodyMedium?.copyWith(color: theme.colorScheme.onSurfaceVariant)),
              ],
            ],
          ),
        ),
      ],
    );
  }
}
