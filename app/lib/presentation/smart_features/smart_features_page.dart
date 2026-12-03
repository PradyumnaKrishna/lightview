// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/settings.dart';
import '../../domain/models/smart_features.dart';
import '../../providers/engine_providers.dart';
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
import '../common_text.dart';
import 'download_dialog.dart';
import 'smart_features_text.dart';

class SmartFeaturesPage extends ConsumerWidget {
  const SmartFeaturesPage({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final features = ref.watch(smartFeaturesProvider);
    final settings = ref.watch(settingsProvider);
    ref.listen(smartFeaturesProvider, (before, after) {
      for (final f in after.value ?? const <SmartFeature>[]) {
        final was = before?.value?.firstWhere((b) => b.feature == f.feature).state;
        if (was is FeatureDownloading && f.state is FeatureOn) {
          showToast(
            context,
            '${featureText(f.feature).title} is on',
            kind: ToastKind.success,
            action: f.feature == Feature.people ? ('Open', () => context.push(Routes.people)) : null,
          );
        }
      }
    });
    return PageScaffold(
      title: 'Smart features',
      body: AsyncBody(
        values: [features, settings],
        errorTitle: loadFailed,
        retryLabel: tryAgain,
        onRetry: () => ref
          ..invalidate(smartFeaturesProvider)
          ..invalidate(settingsProvider),
        builder: (context) => ListView(
          padding: const EdgeInsets.symmetric(vertical: Space.s),
          children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, Space.m),
              child: Text(
                'Runs on this phone. Photos, faces and searches are never sent anywhere.',
                style: context.textStyles.muted,
              ),
            ),
            for (final f in features.requireValue)
              ListRow(
                icon: switch (f.feature) {
                  Feature.people => Icons.people_outline,
                  Feature.photoSearch => Icons.image_search,
                },
                title: featureText(f.feature).title,
                subtitle: _featureStatus(f),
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
            const GroupTitle('When it runs'),
            SwitchRow(
              title: 'Only while charging',
              value: settings.requireValue.analysisWhileChargingOnly,
              onChanged: (on) => ref.read(settingsClientProvider).updateSettings(SetAnalysisWhileChargingOnly(on)),
            ),
            InkWell(
              onTap: () => context.push(Routes.settingsData),
              child: ConstrainedBox(
                constraints: const BoxConstraints(minHeight: minTouchTarget),
                child: Padding(
                  padding: const EdgeInsets.symmetric(horizontal: Space.l, vertical: Space.s),
                  child: Text.rich(
                    TextSpan(
                      text: 'Photos are analysed on this phone. More in ',
                      style: context.textStyles.muted,
                      children: [
                        TextSpan(
                          text: 'Data and battery',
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

/// The size shows only where it helps: before a download.
String _featureStatus(SmartFeature f) => switch (f.state) {
  FeatureOff() => 'Off · ${formatBytes(f.downloadBytes)} download',
  FeatureDownloading(:final fraction) => 'Downloading ${percentText(fraction)}',
  FeatureOn() => ['On', if (f.left > 0) analysisLine(f).toLowerCase()].join(' · '),
  FeatureCantLoad() => 'Can\'t load · download again',
};
