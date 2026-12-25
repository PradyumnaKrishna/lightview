// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../l10n/l10n.dart';
import '../../providers/device_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_list.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../smart_features/smart_features_page.dart';
import 'about_page.dart';
import 'backup_page.dart';
import 'data_battery_page.dart';
import 'google_client_page.dart';
import 'storage_page.dart';

/// On a wide window the list stays, and the page of the row picked opens beside it.
class SettingsPage extends ConsumerStatefulWidget {
  const SettingsPage({super.key});

  @override
  ConsumerState<SettingsPage> createState() => _SettingsPageState();
}

class _SettingsPageState extends ConsumerState<SettingsPage> {
  static const double _listWidth = 360;

  int _open = 0;

  static List<({IconData icon, String title, String route, Widget page})> _pages(AppLocalizations l10n) => [
    (
      icon: Icons.cloud_outlined,
      title: l10n.settingsBackupAndSync,
      route: Routes.settingsBackup,
      page: const BackupPage(),
    ),
    (
      icon: Icons.swap_vert,
      title: l10n.settingsDataAndBattery,
      route: Routes.settingsData,
      page: const DataBatteryPage(),
    ),
    (
      icon: Icons.key_outlined,
      title: l10n.settingsGoogleClient,
      route: Routes.settingsGoogleClient,
      page: const GoogleClientPage(),
    ),
    (
      icon: Icons.pie_chart_outline,
      title: l10n.settingsStorage,
      route: Routes.settingsStorage,
      page: const StoragePage(),
    ),
    (
      icon: Icons.auto_awesome_outlined,
      title: l10n.smartFeaturesTitle,
      route: Routes.settingsSmartFeatures,
      page: const SmartFeaturesPage(),
    ),
    (icon: Icons.help_outline, title: l10n.settingsAbout, route: Routes.settingsAbout, page: const AboutPage()),
  ];

  Future<void> _sendDiagnostics() async {
    final l10n = context.l10n;
    final send = await confirm(
      context,
      title: l10n.settingsSendDiagnostics,
      message: l10n.settingsSendDiagnosticsMessage,
      action: l10n.settingsSendDiagnosticsAction,
    );
    if (send) await ref.read(deviceProvider.notifier).shareDiagnostics('');
  }

  @override
  Widget build(BuildContext context) {
    final l10n = context.l10n;
    final wide = MediaQuery.sizeOf(context).width >= Breakpoints.expanded;
    final pages = _pages(l10n);
    final list = PageScaffold(
      title: l10n.settingsTitle,
      actions: [
        IconButton(
          icon: const Icon(Icons.bug_report_outlined),
          tooltip: l10n.settingsSendDiagnostics,
          onPressed: _sendDiagnostics,
        ),
      ],
      body: PageList(
        children: [
          for (final (i, page) in pages.indexed)
            Padding(
              padding: EdgeInsets.symmetric(horizontal: wide ? Space.s : 0),
              child: ListRow(
                icon: page.icon,
                iconColor: context.palette.text,
                title: page.title,
                padding: EdgeInsets.symmetric(horizontal: wide ? Space.l : Space.xl, vertical: Space.xs),
                selected: wide && i == _open,
                onTap: () => wide ? setState(() => _open = i) : context.push(page.route),
              ),
            ),
        ],
      ),
    );
    if (!wide) return list;
    return Row(
      children: [
        SizedBox(
          width: _listWidth,
          child: MediaQuery.removePadding(context: context, removeRight: true, child: list),
        ),
        const VerticalDivider(width: 1),
        Expanded(
          child: MediaQuery.removePadding(
            context: context,
            removeLeft: true,
            child: BesideList(
              // The page's own scrolling, apart from the list's.
              child: PrimaryScrollController.none(
                child: KeyedSubtree(key: ValueKey(_open), child: pages[_open].page),
              ),
            ),
          ),
        ),
      ],
    );
  }
}
