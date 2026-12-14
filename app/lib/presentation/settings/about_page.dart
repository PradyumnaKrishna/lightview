// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:vector_graphics/vector_graphics.dart';

import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';

class AboutPage extends ConsumerWidget {
  const AboutPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final version = ref.watch(appVersionProvider).value;
    final palette = context.palette;
    final text = Theme.of(context).textTheme;
    return PageScaffold(
      title: context.l10n.settingsAbout,
      body: ListView(
        padding: const EdgeInsets.only(bottom: Space.xxl),
        children: [
          Padding(
            padding: const EdgeInsets.fromLTRB(Space.l, Space.xl, Space.l, Space.l),
            child: Column(
              children: [
                const VectorGraphic(
                  loader: AssetBytesLoader('assets/brand/light_view_icon.svg'),
                  width: 96,
                  height: 96,
                  excludeFromSemantics: true,
                ),
                const SizedBox(height: Space.l),
                Text(context.l10n.appTitle, style: context.textStyles.figure),
                const SizedBox(height: Space.m),
                Text(
                  context.l10n.settingsAboutTagline,
                  textAlign: TextAlign.center,
                  style: text.bodyMedium?.copyWith(color: palette.muted),
                ),
              ],
            ),
          ),
          // Its row kept while the version loads, so nothing below jumps.
          ListRow(title: context.l10n.settingsAboutVersion, subtitle: version ?? ' '),
          ListRow(title: context.l10n.settingsAboutDevelopedBy, subtitle: context.l10n.settingsAboutDeveloper),
          // GeoNames asks to be credited; its licence is registered in main.
          ListRow(
            title: context.l10n.settingsAboutLicence,
            subtitle: context.l10n.settingsAboutLicenceName,
            onTap: () => showLicensePage(
              context: context,
              applicationName: context.l10n.appTitle,
              applicationVersion: version,
              applicationLegalese: context.l10n.settingsAboutLegalese,
            ),
          ),
        ],
      ),
    );
  }
}
