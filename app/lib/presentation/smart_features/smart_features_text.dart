// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/smart_features.dart';
import '../../l10n/l10n.dart';
import '../../ui/format.dart';

double fractionDone(int left, int of) => of > 0 ? ((of - left) / of).clamp(0.0, 1.0) : 0;

String _analysisKind(SmartFeature f) => switch (f.feature) {
  Feature.people when f.firstPassDone => 'lookingCloser',
  Feature.people => 'findingFaces',
  Feature.photoSearch => 'indexingPhotos',
};

String analysisTitle(AppLocalizations l10n, SmartFeature f) => l10n.smartFeaturesAnalysis(_analysisKind(f));

String analysisLine(AppLocalizations l10n, SmartFeature f, {bool inline = false}) {
  final kind = _analysisKind(f);
  final title = inline ? l10n.smartFeaturesAnalysisInline(kind) : l10n.smartFeaturesAnalysis(kind);
  return '$title · ${percentText(l10n, fractionDone(f.left, f.total))}';
}

String percentText(AppLocalizations l10n, double fraction) => l10n.smartFeaturesPercent((fraction * 100).floor());

String failureText(AppLocalizations l10n, Feature f, DownloadFailure failure, int bytes, {String? title}) =>
    switch (failure) {
      DownloadFailure.noSpace => l10n.smartFeaturesNoSpace(
        title ?? l10n.smartFeaturesName(f.name),
        formatBytes(l10n, bytes),
      ),
      DownloadFailure.mismatch => l10n.smartFeaturesMismatch,
      DownloadFailure.unreachable => l10n.smartFeaturesUnreachable(l10n.smartFeaturesSource(f.name)),
      DownloadFailure.hostRefused => l10n.smartFeaturesHostRefused,
    };
