// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/smart_features.dart';
import '../../l10n/l10n.dart';
import '../../providers/settings_providers.dart';
import '../../providers/smart_features_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/progress_dialog.dart';
import '../../ui/format.dart';
import '../../ui/typography.dart';
import 'licence_dialog.dart';
import 'smart_features_text.dart';

Future<void> turnOn(BuildContext context, WidgetRef ref, SmartFeature feature) async {
  if (feature.needsConsent && !feature.consented) {
    if (!await showLicence(context, feature)) return;
    await ref.read(smartFeaturesProvider.notifier).acceptLicence(feature.feature);
    if (!context.mounted) return;
  }
  await showDialog<void>(context: context, builder: (_) => _DownloadDialog(feature.feature));
}

class _DownloadDialog extends ConsumerWidget {
  const _DownloadDialog(this.feature);

  final Feature feature;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final features = ref.read(smartFeaturesProvider.notifier);
    final l10n = context.l10n;
    final title = l10n.smartFeaturesName(feature.name);
    SmartFeature? of(AsyncValue<List<SmartFeature>> all) => all.value?.firstWhere((f) => f.feature == feature);
    ref.listen(smartFeaturesProvider.select(of), (before, after) {
      final ended = before?.state is FeatureDownloading && after?.state is! FeatureDownloading;
      // Only while the dialog is on top: hidden, or leaving, it must not close the page under it.
      if (ended && after?.lastFailure == null && ModalRoute.of(context)?.isCurrent == true) Navigator.pop(context);
    });
    final now = of(ref.watch(smartFeaturesProvider));
    final bytes = now == null ? 0 : (now.missingBytes > 0 ? now.missingBytes : now.downloadBytes);
    // A call that failed outright leaves the dialog as it was, to try again.
    void start() => unawaited(features.download(feature).catchError((Object _) {}));
    final close = AppButton(
      emphasis: ButtonEmphasis.plain,
      onPressed: () => Navigator.pop(context),
      label: MaterialLocalizations.of(context).cancelButtonLabel,
    );
    if (now == null) return ProgressDialog(title: title, actions: [close]);
    if (now.state case FeatureDownloading(:final done, :final total, :final fraction)) {
      return ProgressDialog(
        title: l10n.smartFeaturesDownloadingTitle(title),
        fraction: fraction,
        percent: percentText(l10n, fraction),
        lines: [
          l10n.smartFeaturesDoneOf(formatBytes(l10n, done), formatBytes(l10n, total)),
          l10n.smartFeaturesYouCanLeave,
        ],
        actions: [
          AppButton(
            emphasis: ButtonEmphasis.plain,
            onPressed: () => unawaited(features.cancelDownload(feature)),
            label: MaterialLocalizations.of(context).cancelButtonLabel,
          ),
          AppButton(onPressed: () => Navigator.pop(context), label: l10n.commonHide),
        ],
      );
    }
    if (now.lastFailure case final failure?) {
      return AlertDialog(
        title: Text(l10n.smartFeaturesDownloadFailedTitle(title)),
        content: Text(failureText(l10n, feature, failure, bytes), style: context.textStyles.danger),
        actions: [
          close,
          AppButton(onPressed: start, label: l10n.commonTryAgain),
        ],
      );
    }
    final whileCharging = ref.watch(settingsProvider).value?.analysisWhileChargingOnly ?? true;
    return AlertDialog(
      title: Text(l10n.smartFeaturesDownloadTitle(title)),
      content: Text(
        l10n.smartFeaturesDownloadMessage(
          formatBytes(l10n, bytes),
          l10n.smartFeaturesSource(feature.name),
          '$whileCharging',
        ),
      ),
      actions: [
        close,
        AppButton(onPressed: start, label: l10n.smartFeaturesDownload),
      ],
    );
  }
}
