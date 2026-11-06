// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../providers/engine_providers.dart';
import '../../ui/components/group_title.dart';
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
                const SizedBox(height: Space.xs),
                // Its height kept while the version loads, so nothing below jumps.
                Text(
                  version == null ? ' ' : SettingsStrings.version(version),
                  style: text.bodyMedium?.copyWith(color: palette.muted),
                ),
                const SizedBox(height: Space.m),
                Text(
                  SettingsStrings.tagline,
                  textAlign: TextAlign.center,
                  style: text.bodyMedium?.copyWith(color: palette.muted),
                ),
              ],
            ),
          ),
          const ListRow(icon: Icons.lock_outline, title: SettingsStrings.yours, subtitle: SettingsStrings.yoursDetail),
          const ListRow(
            icon: Icons.person_outline,
            title: SettingsStrings.developedBy,
            subtitle: SettingsStrings.developer,
          ),
          const ListRow(
            icon: Icons.gavel_outlined,
            title: SettingsStrings.licenceTitle,
            subtitle: SettingsStrings.licence,
          ),
          const GroupTitle(SettingsStrings.builtWith),
          for (final (title, detail) in SettingsStrings.credits) ListRow(title: title, subtitle: detail),
          const Divider(height: Space.xxl),
          ListRow(
            title: SettingsStrings.licences,
            icon: Icons.description_outlined,
            trailing: const Icon(Icons.chevron_right),
            onTap: () => showLicensePage(context: context, applicationName: name, applicationVersion: version),
          ),
        ],
      ),
    );
  }
}
