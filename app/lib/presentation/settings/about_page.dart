// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../providers/engine_providers.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'settings_strings.dart';

/// Settings › About, as gallery and messenger apps open theirs: the app's mark, name,
/// version and what it is for, centred; then the promise about the user's photos,
/// who made it and its licence, the work it builds on, and the open-source licences
/// page (GeoNames and the ported Immich code are registered there in main).
class AboutPage extends ConsumerWidget {
  const AboutPage({super.key});

  static const name = 'Light View';

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final version = ref.watch(appVersionProvider).value;
    final palette = context.palette;
    final text = Theme.of(context).textTheme;
    return PageScaffold(
      title: SettingsStrings.about,
      body: ListView(
        padding: const EdgeInsets.only(bottom: Space.xxl),
        children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(Space.l, Space.xl, Space.l, Space.l),
            child: Column(
              children: [
                Text(name, style: text.headlineSmall?.copyWith(fontWeight: FontWeight.w600)),
                const SizedBox(height: Space.m),
                Text(
                  'A gallery built on your phone, for memories kept in the cloud.',
                  textAlign: TextAlign.center,
                  style: text.bodyMedium?.copyWith(color: palette.muted),
                ),
              ],
            ),
          ),
          // Its row kept while the version loads, so nothing below jumps.
          ListRow(icon: Icons.info_outline, title: 'Version', subtitle: version ?? ' '),
          const ListRow(icon: Icons.person_outline, title: 'Developed by', subtitle: 'Pradyumna Krishna'),
          // Opens the licences of what Light View builds on: GeoNames and Immich ask to be credited.
          ListRow(
            icon: Icons.gavel_outlined,
            title: 'Licence',
            subtitle: SettingsStrings.licence,
            onTap: () => showLicensePage(context: context, applicationName: name, applicationVersion: version),
          ),
        ],
      ),
    );
  }
}
