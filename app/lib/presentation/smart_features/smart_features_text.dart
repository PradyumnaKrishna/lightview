// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/smart_features.dart';
import '../../ui/format.dart';

({String title, String source}) featureText(Feature f) => switch (f) {
  Feature.people => (title: 'People', source: 'InsightFace\'s release on GitHub'),
  Feature.photoSearch => (title: 'Photo search', source: 'Hugging Face'),
};

double fractionDone(int left, int of) => of > 0 ? ((of - left) / of).clamp(0.0, 1.0) : 0;

String analysisTitle(SmartFeature f) => switch (f.feature) {
  Feature.people when f.firstPassDone => 'Looking closer',
  Feature.people => 'Finding faces',
  Feature.photoSearch => 'Indexing photos',
};

String analysisLine(SmartFeature f) => '${analysisTitle(f)} · ${percentText(fractionDone(f.left, f.total))}';

String percentText(double fraction) => '${(fraction * 100).floor()}%';

/// Why [f]'s download of [bytes] failed, for the user; [title] names what was downloaded,
/// when it isn't the feature itself.
String failureText(Feature f, DownloadFailure failure, int bytes, {String? title}) => switch (failure) {
  DownloadFailure.noSpace => 'Not enough space: ${title ?? featureText(f).title} needs ${formatBytes(bytes)}.',
  DownloadFailure.mismatch => 'The download didn\'t match the expected file. Nothing was installed.',
  DownloadFailure.unreachable => 'Couldn\'t reach ${featureText(f).source}. Check the connection and try again.',
  DownloadFailure.hostRefused =>
    'The download was sent somewhere Light View doesn\'t download from. Nothing was installed.',
};
