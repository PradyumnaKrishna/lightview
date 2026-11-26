// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/smart_features.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/dialogs.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/toast.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../common_text.dart';
import 'download_dialog.dart';
import 'licence_dialog.dart';
import 'smart_features_text.dart';

/// One smart feature's page: its state, size, models and
/// licence, and Remove; Download again while it can't load, and Download while it works
/// without a file it needs for Standard.
class SmartFeaturePage extends ConsumerWidget {
  const SmartFeaturePage({super.key, required this.feature});

  final Feature feature;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final features = ref.watch(smartFeaturesProvider);
    final wording = featureText(feature);
    final title = wording.title;
    return PageScaffold(
      title: title,
      body: AsyncBody(
        values: [features],
        errorTitle: loadFailed,
        retryLabel: tryAgain,
        onRetry: () => ref.invalidate(smartFeaturesProvider),
        builder: (context) {
          final f = features.requireValue.firstWhere((f) => f.feature == feature);
          return ListView(
            padding: const EdgeInsets.symmetric(vertical: Space.s),
            children: [
              Padding(
                padding: const EdgeInsets.symmetric(horizontal: Space.l, vertical: Space.s),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  spacing: Space.s,
                  children: [
                    Text(switch (f.state) {
                      FeatureCantLoad(:final reason) => 'Can\'t load: $reason. Download it again.',
                      final state => featureValue(state),
                    }, style: Theme.of(context).textTheme.titleMedium),
                    Text('${wording.summary}.', style: context.textStyles.muted),
                    if (f.state is FeatureOn && f.missingBytes > 0) ...[
                      Text('Standard needs one more file (${formatBytes(f.missingBytes)})'),
                      if (f.lastFailure case final failure?)
                        Text(failureText(feature, failure, f.missingBytes), style: context.textStyles.danger),
                      AppButton(
                        emphasis: ButtonEmphasis.tonal,
                        onPressed: () => turnOn(context, ref, f),
                        label: 'Download',
                      ),
                    ],
                    if (f.state is FeatureCantLoad)
                      AppButton(
                        emphasis: ButtonEmphasis.tonal,
                        onPressed: () => turnOn(context, ref, f),
                        label: 'Download again',
                      ),
                  ],
                ),
              ),
              const Divider(),
              ListRow(title: 'Size', trailing: Text(formatBytes(f.installedBytes))),
              ListRow(title: 'Models', subtitle: wording.models),
              ListRow(
                title: 'Licence',
                subtitle: wording.licence ?? f.licenceName,
                onTap: () => showLicence(context, f, forConsent: false),
              ),
              const Divider(),
              if (f.state is FeatureOn)
                ListRow(
                  title: 'Analyse again',
                  subtitle: 'Find everything again from the previews on this phone',
                  onTap: () => _analyseAgain(context, ref),
                ),
              ListRow(title: 'Remove', destructive: true, onTap: () => _remove(context, ref)),
            ],
          );
        },
      ),
    );
  }

  Future<void> _analyseAgain(BuildContext context, WidgetRef ref) async {
    final title = featureText(feature).title;
    final sure = await confirm(
      context,
      title: 'Analyse again?',
      message:
          'What $title found is forgotten and found again from the previews on this phone, while charging. '
          'Nothing is downloaded. Names and corrections stay.',
      action: 'Analyse again',
    );
    if (!sure || !context.mounted) return;
    final started = await ref.read(smartFeaturesClientProvider).analyseAgain(feature);
    if (!context.mounted) return;
    showToast(context, started ? 'Analysing again' : '$title isn\'t on');
  }

  Future<void> _remove(BuildContext context, WidgetRef ref) async {
    final title = featureText(feature).title;
    final sure = await confirm(
      context,
      title: 'Remove $title?',
      message: 'This removes the model and what it found in your photos. Names you gave stay.',
      action: 'Remove',
      destructive: true,
    );
    if (!sure || !context.mounted) return;
    final removed = await ref.read(smartFeaturesClientProvider).remove(feature);
    if (!context.mounted) return;
    if (!removed) {
      showToast(context, '$title is downloading: cancel it first');
      return;
    }
    showToast(context, '$title removed');
    context.pop();
  }
}
