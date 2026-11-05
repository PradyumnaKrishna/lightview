// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../providers/engine_providers.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import 'settings_strings.dart';

/// Settings › About: the name, version, developer and licence, and the open-source
/// licences page (GeoNames and the ported Immich code are registered there in main).
class AboutPage extends ConsumerWidget {
  const AboutPage({super.key});

  static const name = 'Light View';

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final version = ref.watch(appVersionProvider).value;
    return PageScaffold(
      title: SettingsStrings.about,
      body: ListView(
        children: [
          ListRow(title: name, subtitle: version == null ? null : SettingsStrings.version(version)),
          const ListRow(title: SettingsStrings.developer),
          const ListRow(title: SettingsStrings.licence),
          ListRow(
            title: SettingsStrings.licences,
            icon: Icons.description_outlined,
            onTap: () => showLicensePage(context: context, applicationName: name, applicationVersion: version),
          ),
        ],
      ),
    );
  }
}
