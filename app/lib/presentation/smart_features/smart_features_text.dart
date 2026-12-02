// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/smart_features.dart';
import '../../ui/format.dart';

// Wording shared by Settings › Smart features, its component page and its dialogs.

/// A feature's wording: what it is called, where its models come from, and, for a licence
/// the user accepts first, the consent dialog's.
typedef FeatureText = ({String title, String source, ({String title, String intro, String outro})? consent});

FeatureText featureText(Feature f) => switch (f) {
  Feature.people => (
    title: 'People',
    source: 'InsightFace\'s release on GitHub',
    consent: (
      title: 'InsightFace\'s licence',
      intro: 'People uses face models from InsightFace. Their licence allows non-commercial research use only:',
      outro: 'You accept it for this phone. The models come from InsightFace\'s own release.',
    ),
  ),
  Feature.photoSearch => (title: 'Photo search', source: 'Hugging Face', consent: null),
};

double fractionDone(int left, int of) => of > 0 ? ((of - left) / of).clamp(0.0, 1.0) : 0;

/// What [f]'s analysis is working on: "Finding faces", then "Looking closer".
String analysisTitle(SmartFeature f) => switch (f.feature) {
  Feature.people when f.firstPassDone => 'Looking closer',
  Feature.people => 'Finding faces',
  Feature.photoSearch => 'Indexing photos',
};

/// What an On feature's analysis is doing, "Finding faces · 63%"; null when nothing is left.
String? analysisLine(SmartFeature f) {
  if (f.state is! FeatureOn || f.left == 0) return null;
  return '${analysisTitle(f)} · ${percentText(fractionDone(f.left, f.total))}';
}

/// The feature's state and what it is doing, as its row's subtitle. The size shows only
/// where it helps: before a download.
String featureStatus(SmartFeature f) => switch (f.state) {
  FeatureOff() => 'Off · ${formatBytes(f.downloadBytes)} download',
  FeatureDownloading(:final fraction) => 'Downloading ${percentText(fraction)}',
  FeatureOn() => ['On', if (analysisLine(f) case final line?) line.toLowerCase()].join(' · '),
  FeatureCantLoad() => 'Can\'t load · download again',
};

/// People's [mode] by name.
String modeName(PeopleMode mode) => switch (mode) {
  PeopleMode.standard => 'Standard',
  PeopleMode.mostAccurate => 'Most accurate',
};

/// A share done, 0–1, as a whole percent: "40%".
String percentText(double fraction) => '${(fraction * 100).floor()}%';
