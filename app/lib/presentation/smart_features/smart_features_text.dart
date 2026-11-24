// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/smart_features.dart';

// Wording shared by Settings › Smart features, its component page and its dialogs.

/// The feature's name.
String featureTitle(Feature f) => switch (f) {
  Feature.people => 'People',
  Feature.photoSearch => 'Photo search',
};

/// What the feature does, as one line.
String featureSummary(Feature f) => switch (f) {
  Feature.people => 'Find and name the people in your photos',
  Feature.photoSearch => 'Find photos by what\'s in them',
};

/// The feature's state as its row's value.
String featureValue(FeatureState s) => switch (s) {
  FeatureOff() => 'Off',
  FeatureDownloading(:final fraction) => 'Downloading ${percentText(fraction)}',
  FeatureOn() => 'On',
  FeatureCantLoad() => 'Can\'t load',
};

/// A download's progress, 0–1, as a whole percent: "40%".
String percentText(double fraction) => '${(fraction * 100).floor()}%';
