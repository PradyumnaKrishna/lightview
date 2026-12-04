// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../domain/models/smart_features.dart';
import 'command.dart';
import 'engine_providers.dart';

/// The one listener of their channel, while anything watches it.
final smartFeaturesProvider = StreamNotifierProvider.autoDispose<SmartFeatures, List<SmartFeature>>(SmartFeatures.new);

class SmartFeatures extends StreamNotifier<List<SmartFeature>> {
  @override
  Stream<List<SmartFeature>> build() => ref.watch(smartFeaturesClientProvider).features();

  Future<void> acceptLicence(Feature feature) =>
      ref.command((read) => read(smartFeaturesClientProvider).acceptLicence(feature));

  Future<void> download(Feature feature) => ref.command((read) => read(smartFeaturesClientProvider).download(feature));

  Future<void> cancelDownload(Feature feature) =>
      ref.command((read) => read(smartFeaturesClientProvider).cancelDownload(feature));

  Future<ModeOutcome> setMode(PeopleMode mode) =>
      ref.command((read) => read(smartFeaturesClientProvider).setMode(mode));

  /// False while it downloads or changes mode.
  Future<bool> remove(Feature feature) => ref.command((read) => read(smartFeaturesClientProvider).remove(feature));
}
