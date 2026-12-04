// SPDX-License-Identifier: GPL-3.0-or-later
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
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/switch_row.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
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
        builder: (context) => ListView(
          padding: const EdgeInsets.symmetric(vertical: Space.s),
          children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, Space.m),
              child: Text(l10n.smartFeaturesIntro, style: context.textStyles.muted),
            ),
            for (final f in features.requireValue)
              ListRow(
                icon: switch (f.feature) {
                  Feature.people => Icons.people_outline,
                  Feature.photoSearch => Icons.image_search,
                },
                title: l10n.smartFeaturesName(f.feature.name),
                subtitle: _featureStatus(l10n, f),
                progress: f.state is FeatureOn ? f.firstPassFraction : null,
                trailing: switch (f.state) {
                  FeatureOff() => Icon(Icons.download_outlined, color: context.palette.muted),
                  FeatureDownloading(:final fraction) => SizedBox.square(
                    dimension: IconSizes.regular,
                    child: CircularProgressIndicator(value: fraction, strokeWidth: 3),
                  ),
                  FeatureOn() || FeatureCantLoad() => Icon(Icons.chevron_right, color: context.palette.muted),
                },
                onTap: () => switch (f.state) {
                  FeatureOff() || FeatureDownloading() => turnOn(context, ref, f),
                  FeatureOn() || FeatureCantLoad() => context.push(Routes.smartFeature(f.feature)),
                },
              ),
            GroupTitle(l10n.smartFeaturesWhenItRuns),
            SwitchRow(
              title: l10n.settingsDataChargingTitle,
              value: settings.requireValue.analysisWhileChargingOnly,
              onChanged: (on) => ref.read(settingsProvider.notifier).change(SetAnalysisWhileChargingOnly(on)),
            ),
            InkWell(
              onTap: () => context.push(Routes.settingsData),
              child: ConstrainedBox(
                constraints: const BoxConstraints(minHeight: minTouchTarget),
                child: Padding(
                  padding: const EdgeInsets.symmetric(horizontal: Space.l, vertical: Space.s),
                  child: Text.rich(
                    TextSpan(
                      text: l10n.smartFeaturesMoreIn,
                      style: context.textStyles.muted,
                      children: [
                        TextSpan(
                          text: l10n.settingsDataAndBattery,
                          style: TextStyle(color: context.palette.accent, decoration: TextDecoration.underline),
                        ),
                      ],
                    ),
                  ),
                ),
              ),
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
