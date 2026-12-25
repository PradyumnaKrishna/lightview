// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/settings.dart';
import '../../domain/models/smart_features.dart';
import '../../l10n/l10n.dart';
import '../../providers/settings_providers.dart';
import '../../providers/smart_features_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/group_title.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_list.dart';
import '../../ui/components/page_note.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/switch_row.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import 'download_dialog.dart';
import 'smart_features_text.dart';

class SmartFeaturesPage extends ConsumerWidget {
  const SmartFeaturesPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final features = ref.watch(smartFeaturesProvider);
    final settings = ref.watch(settingsProvider);
    final l10n = context.l10n;
    ref.listen(smartFeaturesProvider, (before, after) {
      for (final f in after.value ?? const <SmartFeature>[]) {
        final was = before?.value?.firstWhere((b) => b.feature == f.feature).state;
        if (was is FeatureDownloading && f.state is FeatureOn) {
          showToast(
            context,
            l10n.smartFeaturesIsOn(l10n.smartFeaturesName(f.feature.name)),
            kind: ToastKind.success,
            action: f.feature == Feature.people ? (l10n.commonOpen, () => context.push(Routes.people)) : null,
          );
        }
      }
    });
    return PageScaffold(
      title: l10n.smartFeaturesTitle,
      body: AsyncBody(
        values: [features, settings],
        onRetry: () => ref
          ..invalidate(smartFeaturesProvider)
          ..invalidate(settingsProvider),
        builder: (context) => PageList(
          children: [
            for (final f in features.requireValue)
              ListRow(
                icon: switch (f.feature) {
                  Feature.people => Icons.people_outline,
                  Feature.photoSearch => Icons.image_search,
                },
                title: l10n.smartFeaturesName(f.feature.name),
                subtitle: _featureStatus(l10n, f),
                progress: switch (f.state) {
                  FeatureDownloading(:final fraction) => fraction,
                  FeatureOn() when f.left > 0 => fractionDone(f.left, f.total),
                  _ => null,
                },
                trailing: f.state is FeatureOff ? Icon(Icons.download_outlined, color: context.palette.muted) : null,
                chevron: f.state is FeatureOn || f.state is FeatureCantLoad,
                onTap: () => switch (f.state) {
                  FeatureOff() || FeatureDownloading() => unawaited(turnOn(context, f.feature)),
                  FeatureOn() || FeatureCantLoad() => context.push(Routes.smartFeature(f.feature)),
                },
              ),
            GroupTitle(l10n.smartFeaturesWhenItRuns),
            SwitchRow(
              title: l10n.settingsDataChargingTitle,
              value: settings.requireValue.analysisWhileChargingOnly,
              onChanged: (on) => ref.read(settingsProvider.notifier).change(SetAnalysisWhileChargingOnly(on)),
            ),
            PageNote(
              l10n.smartFeaturesIntro,
              icon: Icons.lock_outline,
              padding: const EdgeInsets.fromLTRB(Space.l, Space.xl, Space.l, Space.s),
            ),
          ],
        ),
      ),
    );
  }
}

String _featureStatus(AppLocalizations l10n, SmartFeature f) => switch (f.state) {
  FeatureOff() => l10n.smartFeaturesStatusOff(formatBytes(l10n, f.downloadBytes)),
  FeatureDownloading(:final fraction) => l10n.smartFeaturesStatusDownloading(percentText(l10n, fraction)),
  FeatureOn() => [l10n.smartFeaturesStatusOn, if (f.left > 0) analysisLine(l10n, f, inline: true)].join(' · '),
  FeatureCantLoad() => l10n.smartFeaturesStatusCantLoad,
};
