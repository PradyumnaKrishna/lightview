// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/format.dart';
import 'settings_strings.dart';

/// Settings: one row per page, each with its current value.
class SettingsPage extends ConsumerWidget {
  const SettingsPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final status = ref.watch(statusProvider).value;
    final settings = ref.watch(settingsProvider).value;
    final storage = ref.watch(storageProvider).value;
    return PageScaffold(
      title: SettingsStrings.title,
      body: ListView(
        children: [
          ListRow(
            icon: Icons.sync,
            title: SettingsStrings.sync,
            subtitle: SettingsStrings.syncState(status),
            onTap: () => context.push(Routes.settingsSync),
          ),
          ListRow(
            icon: Icons.image_outlined,
            title: SettingsStrings.previews,
            subtitle: settings == null ? null : SettingsStrings.scope(settings.previewScope),
            onTap: () => context.push(Routes.settingsPreviews),
          ),
          ListRow(
            icon: Icons.pie_chart_outline,
            title: SettingsStrings.storage,
            subtitle: storage == null ? null : formatBytes(storage.values.fold(0, (a, b) => a + b)),
            onTap: () => context.push(Routes.settingsStorage),
          ),
          ListRow(
            icon: Icons.settings_backup_restore,
            title: SettingsStrings.backup,
            onTap: () => context.push(Routes.settingsBackup),
          ),
          ListRow(
            icon: Icons.nightlight_outlined,
            title: SettingsStrings.background,
            onTap: () => context.push(Routes.settingsBackground),
          ),
          ListRow(
            icon: Icons.info_outline,
            title: SettingsStrings.about,
            onTap: () => context.push(Routes.settingsAbout),
          ),
        ],
      ),
    );
  }
}
