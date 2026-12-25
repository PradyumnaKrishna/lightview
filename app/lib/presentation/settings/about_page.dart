// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/flower.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_list.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'open_page.dart';

class AboutPage extends ConsumerWidget {
  const AboutPage({super.key});

  static const _source = 'https://github.com/PradyumnaKrishna/lightview';
  static const _privacy = 'https://lightview.onpy.in/privacy/';

  /// As wide as the links read well, on a window with room for more.
  static const double _column = 440;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final l10n = context.l10n;
    final version = ref.watch(appVersionProvider).value;
    final links = [
      ListRow(icon: Icons.code, title: l10n.settingsAboutSource, onTap: () => openPage(context, ref, _source)),
      ListRow(
        icon: Icons.shield_outlined,
        title: l10n.settingsAboutPrivacy,
        onTap: () => openPage(context, ref, _privacy),
      ),
      // GeoNames asks to be credited; its licence is registered in main.
      ListRow(
        icon: Icons.description_outlined,
        title: l10n.settingsAboutLicences,
        subtitle: l10n.settingsAboutLicenceName,
        onTap: () => showLicensePage(
          context: context,
          applicationName: l10n.appTitle,
          applicationVersion: version,
          applicationLegalese: l10n.settingsAboutLegalese,
        ),
      ),
      ListRow(
        icon: Icons.person_outline,
        title: l10n.settingsAboutDeveloperTitle,
        subtitle: l10n.settingsAboutDeveloper,
      ),
    ];
    return PageScaffold(
      title: l10n.settingsAbout,
      body: LayoutBuilder(
        builder: (context, space) {
          if (space.maxWidth < Breakpoints.medium) {
            return PageList(
              children: [
                _Identity(version, centred: false),
                const Divider(height: Space.l, indent: Space.l, endIndent: Space.l),
                ...links,
              ],
            );
          }
          final column = Column(mainAxisSize: MainAxisSize.min, children: links);
          if (space.maxWidth < Breakpoints.expanded) {
            return SingleChildScrollView(
              padding: const EdgeInsets.symmetric(vertical: Space.xxl),
              child: Center(
                child: SizedBox(
                  width: _column,
                  child: Column(spacing: Space.xl, children: [_Identity(version, centred: true), column]),
                ),
              ),
            );
          }
          return Center(
            child: SizedBox(
              width: 2 * _column,
              child: Row(
                children: [
                  Expanded(child: _Identity(version, centred: true)),
                  Expanded(child: SingleChildScrollView(child: column)),
                ],
              ),
            ),
          );
        },
      ),
    );
  }
}

/// The flower, the name, the version and the tagline: in a line on a phone, stacked where there is room.
class _Identity extends StatelessWidget {
  const _Identity(this.version, {required this.centred});

  final String? version;
  final bool centred;

  @override
  Widget build(BuildContext context) {
    final l10n = context.l10n;
    final version = this.version;
    final flower = Flower(size: centred ? 128 : 72);
    final name = Column(
      mainAxisSize: MainAxisSize.min,
      crossAxisAlignment: centred ? CrossAxisAlignment.center : CrossAxisAlignment.start,
      children: [
        Text(l10n.appTitle, style: Theme.of(context).textTheme.headlineSmall),
        // Its line kept while the version loads, so nothing below jumps.
        Text(version == null ? '' : l10n.settingsAboutVersion(version), style: context.textStyles.muted),
      ],
    );
    final tagline = Text(
      l10n.settingsAboutTagline,
      style: context.textStyles.muted,
      textAlign: centred ? TextAlign.center : null,
    );
    return Padding(
      padding: const EdgeInsets.all(Space.l),
      child: centred
          ? Column(mainAxisSize: MainAxisSize.min, spacing: Space.l, children: [flower, name, tagline])
          : Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              spacing: Space.l,
              children: [
                Row(
                  spacing: Space.l,
                  children: [
                    flower,
                    Expanded(child: name),
                  ],
                ),
                tagline,
              ],
            ),
    );
  }
}
