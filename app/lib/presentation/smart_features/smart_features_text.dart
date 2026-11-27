// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/smart_features.dart';
import '../../ui/format.dart';

// Wording shared by Settings › Smart features, its component page and its dialogs.

/// A feature's wording: what it is called and does, where its models come from and what
/// they are, its licence in short (null to show the engine's name for it), and, for a
/// licence the user accepts first, the consent dialog's.
typedef FeatureText = ({
  String title,
  String summary,
  String source,
  String models,
  String? licence,
  ({String title, String intro, String outro})? consent,
});

FeatureText featureText(Feature f) => switch (f) {
  Feature.people => (
    title: 'People',
    summary: 'Find and name the people in your photos',
    source: 'InsightFace\'s release on GitHub',
    models: 'InsightFace buffalo_sc (SCRFD and MobileFaceNet) and det_2.5g (SCRFD)',
    licence: 'Non-commercial research only',
    consent: (
      title: 'InsightFace\'s licence',
      intro: 'People uses face models from InsightFace. Their licence allows non-commercial research use only:',
      outro: 'You accept it for this phone. The models come from InsightFace\'s own release.',
    ),
  ),
  Feature.photoSearch => (
    title: 'Photo search',
    summary: 'Find photos by what\'s in them',
    source: 'Hugging Face',
    models: 'SigLIP, image half (Xenova\'s int8 files)',
    licence: null,
    consent: null,
  ),
};

/// The feature's state as its row's value.
String featureValue(FeatureState s) => switch (s) {
  FeatureOff() => 'Off',
  FeatureDownloading(:final fraction) => 'Downloading ${percentText(fraction)}',
  FeatureOn() => 'On',
  FeatureCantLoad() => 'Can\'t load',
};

/// "1,240 of 15,700": the photos [f]'s first pass has done, of what it covers.
String doneOfText(SmartFeature f) => '${formatCount(f.total - f.left)} of ${formatCount(f.total)}';

/// What an On feature's analysis is doing, "Finding faces · 1,240 of 15,700"; null when nothing is left.
String? analysisLine(SmartFeature f) {
  if (f.state is! FeatureOn || f.left == 0) return null;
  return switch (f.feature) {
    Feature.people when f.firstPassDone => 'Looking closer · ${formatCount(f.left)} left',
    Feature.people => 'Finding faces · ${doneOfText(f)}',
    Feature.photoSearch => 'Indexing photos · ${doneOfText(f)}',
  };
}

/// The feature's state and what it is doing, as its row's subtitle. The size shows only
/// where it helps: before a download.
String featureStatus(SmartFeature f) => switch (f.state) {
  FeatureOff() => 'Off · ${formatBytes(f.downloadBytes)} download',
  FeatureDownloading(:final fraction) => 'Downloading ${percentText(fraction)}',
  FeatureOn() => ['On', if (analysisLine(f) case final line?) line.toLowerCase()].join(' · '),
  FeatureCantLoad() => 'Can\'t load · download again',
};

/// A download's progress, 0–1, as a whole percent: "40%".
String percentText(double fraction) => '${(fraction * 100).floor()}%';
