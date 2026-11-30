// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/smart_features.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/progress_line.dart';
import '../../ui/components/spinner.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'licence_dialog.dart';
import 'smart_features_text.dart';

/// Turns [feature] on: its licence first where it needs the user's consent on this phone
/// and hasn't had it, then the download dialog. Reopens the dialog on a download under
/// way, with its progress.
Future<void> turnOn(BuildContext context, WidgetRef ref, SmartFeature feature) async {
  if (feature.needsConsent && !feature.consented) {
    if (!await showLicence(context, feature)) return;
    await ref.read(smartFeaturesClientProvider).acceptLicence(feature.feature);
    if (!context.mounted) return;
  }
  await showDialog<void>(context: context, builder: (_) => _DownloadDialog(feature.feature));
}

/// The download dialog: what it downloads, then its progress
/// with Cancel and Hide, or why it failed with Try again. It follows the feature's state
/// in the engine, so it shows a download under way however it was opened, and closes once
/// the feature is on (the page says so).
class _DownloadDialog extends ConsumerWidget {
  const _DownloadDialog(this.feature);

  final Feature feature;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final client = ref.read(smartFeaturesClientProvider);
    final title = featureText(feature).title;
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
        title: Text('Downloading $title'),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          spacing: Space.s,
          children: [
            Row(
              spacing: Space.m,
              children: [
                Expanded(child: ProgressLine(value: fraction)),
                Text(percentText(fraction)),
              ],
            ),
            Text('${formatBytes(done)} of ${formatBytes(total)}'),
            const Text('You can leave: it goes on in the background.'),
          ],
        ),
        actions: [
          TextButton(
            onPressed: () => unawaited(client.cancelDownload(feature)),
            child: Text(MaterialLocalizations.of(context).cancelButtonLabel),
          ),
          FilledButton(onPressed: () => Navigator.pop(context), child: const Text('Hide')),
        ],
      );
    }
    if (now.lastFailure case final failure?) {
      return AlertDialog(
        title: Text('Couldn\'t download $title'),
        content: Text(failureText(feature, failure, bytes), style: context.textStyles.danger),
        actions: [
          close,
          FilledButton(onPressed: start, child: const Text('Try again')),
        ],
      );
    }
    final whileCharging = ref.watch(settingsProvider).value?.analysisWhileChargingOnly ?? true;
    return AlertDialog(
      title: Text('Download $title?'),
      content: Text(
        '${formatBytes(bytes)} from ${featureText(feature).source}. '
        '${whileCharging ? 'Photos are analysed while charging.' : 'Photos are analysed in the background.'}',
      ),
      actions: [
        close,
        FilledButton(onPressed: start, child: const Text('Download')),
      ],
    );
  }
}

/// Why [f]'s download of [bytes] failed, for the user; [title] names what was downloaded,
/// when it isn't the feature itself.
String failureText(Feature f, DownloadFailure failure, int bytes, {String? title}) => switch (failure) {
  DownloadFailure.noSpace => 'Not enough space: ${title ?? featureText(f).title} needs ${formatBytes(bytes)}.',
  DownloadFailure.mismatch => 'The download didn\'t match the expected file. Nothing was installed.',
  DownloadFailure.unreachable => 'Couldn\'t reach ${featureText(f).source}. Check the connection and try again.',
  DownloadFailure.hostRefused =>
    'The download was sent somewhere Light View doesn\'t download from. Nothing was installed.',
};
