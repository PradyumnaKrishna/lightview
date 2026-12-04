// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/smart_features.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/progress_line.dart';
import '../../ui/components/spinner.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'licence_dialog.dart';
import 'smart_features_text.dart';

Future<void> turnOn(BuildContext context, WidgetRef ref, SmartFeature feature) async {
  if (feature.needsConsent && !feature.consented) {
    if (!await showLicence(context, feature)) return;
    await ref.read(smartFeaturesClientProvider).acceptLicence(feature.feature);
    if (!context.mounted) return;
  }
  await showDialog<void>(context: context, builder: (_) => _DownloadDialog(feature.feature));
}

/// Follows the engine's state, so it shows a download under way however it was opened.
class _DownloadDialog extends ConsumerWidget {
  const _DownloadDialog(this.feature);

  final Feature feature;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final client = ref.read(smartFeaturesClientProvider);
    final l10n = context.l10n;
    final title = l10n.smartFeaturesName(feature.name);
    SmartFeature? of(AsyncValue<List<SmartFeature>> all) => all.value?.firstWhere((f) => f.feature == feature);
    ref.listen(smartFeaturesProvider.select(of), (before, after) {
      final ended = before?.state is FeatureDownloading && after?.state is! FeatureDownloading;
      // Only while the dialog is on top: hidden, or leaving, it must not close the page under it.
      if (ended && after?.lastFailure == null && ModalRoute.of(context)?.isCurrent == true) Navigator.pop(context);
    });
    final now = of(ref.watch(smartFeaturesProvider));
    // A feature that is on and lacks a file downloads that alone.
    final bytes = now == null ? 0 : (now.missingBytes > 0 ? now.missingBytes : now.downloadBytes);
    // How it went comes through the stream the dialog follows; a call that failed outright
    // leaves the dialog as it was, to try again.
    void start() => unawaited(client.download(feature).catchError((Object _) {}));
    final close = TextButton(
      onPressed: () => Navigator.pop(context),
      child: Text(MaterialLocalizations.of(context).cancelButtonLabel),
    );
    if (now == null) return const AlertDialog(content: Spinner());
    if (now.state case FeatureDownloading(:final done, :final total, :final fraction)) {
      return AlertDialog(
        title: Text(l10n.smartFeaturesDownloadingTitle(title)),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          spacing: Space.s,
          children: [
            Row(
              spacing: Space.m,
              children: [
                Expanded(child: ProgressLine(value: fraction)),
                Text(percentText(l10n, fraction)),
              ],
            ),
            Text(l10n.smartFeaturesDoneOf(formatBytes(l10n, done), formatBytes(l10n, total))),
            Text(l10n.smartFeaturesYouCanLeave),
          ],
        ),
        actions: [
          TextButton(
            onPressed: () => unawaited(client.cancelDownload(feature)),
            child: Text(MaterialLocalizations.of(context).cancelButtonLabel),
          ),
          FilledButton(onPressed: () => Navigator.pop(context), child: Text(l10n.commonHide)),
        ],
      );
    }
    if (now.lastFailure case final failure?) {
      return AlertDialog(
        title: Text(l10n.smartFeaturesDownloadFailedTitle(title)),
        content: Text(failureText(l10n, feature, failure, bytes), style: context.textStyles.danger),
        actions: [
          close,
          FilledButton(onPressed: start, child: Text(l10n.commonTryAgain)),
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
        FilledButton(onPressed: start, child: Text(l10n.smartFeaturesDownload)),
      ],
    );
  }
}
