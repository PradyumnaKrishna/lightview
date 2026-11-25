// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/smart_features.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../common_text.dart';
import 'download_dialog.dart';
import 'smart_features_text.dart';

/// Settings › Smart features: People and Photo search, each
/// with its state; Off opens its licence (People) and download, a download under way
/// reopens its progress, On or Can't load opens the feature's page. A feature turning on
/// is told here, whether its dialog is open or hidden.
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
          showToast(context, '${featureText(f.feature).title} is on', kind: ToastKind.success);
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
                title: featureText(f.feature).title,
                subtitle: '${featureText(f.feature).summary} · ${formatBytes(f.downloadBytes)}',
                trailing: Text(featureValue(f.state)),
                onTap: () => switch (f.state) {
                  FeatureOff() || FeatureDownloading() => turnOn(context, ref, f),
                  FeatureOn() || FeatureCantLoad() => context.push(Routes.smartFeature(f.feature)),
                },
              ),
            const Divider(),
            Padding(
              padding: const EdgeInsets.all(Space.l),
              child: Text(
                settings.requireValue.analysisWhileChargingOnly
                    ? 'Analysis runs while charging. Data and battery › Only while charging.'
                    : 'Analysis runs in the background.',
                style: context.textStyles.muted,
              ),
            ),
          ],
        ),
      ),
    );
  }
}
