// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../domain/models/people.dart';
import '../domain/models/settings.dart';
import '../domain/models/smart_features.dart';
import 'engine_providers.dart';

/// null until the features are known.
final peopleOnProvider = Provider.autoDispose<bool?>(
  (ref) => ref.watch(smartFeaturesProvider).value?.any((f) => f.feature == Feature.people && f.state is FeatureOn),
);

/// The picture of [Face] as a file path, or null while its photo has none. Kept while
/// anything shows that face, so a grid rebuilding asks only once.
final faceImageProvider = FutureProvider.autoDispose.family<String?, Face>(
  (ref, face) => ref.watch(peopleClientProvider).faceImage(face),
);

/// The faces in an item, asked again whenever people change (a face named, moved or
/// ignored).
final facesInProvider = FutureProvider.autoDispose.family<List<FaceInItem>, String>((ref, itemId) {
  ref.watch(peopleProvider.select((p) => p.value));
  return ref.watch(peopleClientProvider).facesIn(itemId);
});

/// The people picked last in the picker, latest first, at most five: its Recent row. Kept
/// in the settings on this phone, so they stay across app restarts.
final recentPicksProvider = NotifierProvider<RecentPicks, List<String>>(RecentPicks.new);

class RecentPicks extends Notifier<List<String>> {
  @override
  List<String> build() => ref.watch(settingsProvider).value?.recentPeople ?? const [];

  void picked(String id) {
    state = [id, ...state.where((p) => p != id)].take(5).toList();
    unawaited(ref.read(settingsClientProvider).updateSettings(SetRecentPeople(state)));
  }
}
