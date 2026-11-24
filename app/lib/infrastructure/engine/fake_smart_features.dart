// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import '../../domain/models/smart_features.dart';
import 'clients.dart';

/// Smart features for tests and `ENGINE=fake`: both features Off, People needing its
/// licence accepted, downloads moving in [steps] of [stepTime] each.
class FakeSmartFeatures implements SmartFeaturesClient {
  FakeSmartFeatures({this.steps = 5, this.stepTime = const Duration(milliseconds: 300)});

  final int steps;
  final Duration stepTime;

  /// Fails once, then clears.
  DownloadFailure? failNext;

  final _states = <Feature, FeatureState>{for (final f in Feature.values) f: const FeatureOff()};
  final _consented = <Feature>{};
  final _failures = <Feature, DownloadFailure>{};
  final _cancelled = <Feature>{};
  final _changes = StreamController<List<SmartFeature>>.broadcast();

  /// The features now, as [features] gives them.
  List<SmartFeature> get now => [for (final f in Feature.values) _feature(f)];

  /// Bytes [feature]'s models take on the phone now, for Storage: none while it is off.
  int bytesOnPhone(Feature feature) => _states[feature] is FeatureOn ? _sizes[feature]!.installed : 0;

  @override
  Stream<List<SmartFeature>> features() async* {
    yield now;
    yield* _changes.stream;
  }

  @override
  Future<void> acceptLicence(Feature feature) async {
    _consented.add(feature);
    _changed();
  }

  @override
  Future<void> download(Feature feature) async {
    if (_licences[feature]!.needsConsent && !_consented.contains(feature)) return;
    if (_states[feature] is FeatureDownloading) return;
    final total = _sizes[feature]!.download;
    _failures.remove(feature);
    _cancelled.remove(feature);
    for (var i = 0; i <= steps; i++) {
      if (_cancelled.remove(feature)) {
        _states[feature] = const FeatureOff();
        _changed();
        return;
      }
      _states[feature] = FeatureDownloading(total * i ~/ steps, total);
      _changed();
      if (i < steps) await Future<void>.delayed(stepTime);
    }
    if (failNext case final failure?) {
      failNext = null;
      _failures[feature] = failure;
      _states[feature] = const FeatureOff();
      _changed();
      return;
    }
    _states[feature] = const FeatureOn();
    _changed();
  }

  @override
  Future<void> cancelDownload(Feature feature) async {
    if (_states[feature] is FeatureDownloading) _cancelled.add(feature);
  }

  @override
  Future<bool> remove(Feature feature) async {
    if (_states[feature] is FeatureDownloading) return false;
    _states[feature] = const FeatureOff();
    _changed();
    return true;
  }

  @override
  Future<bool> analyseAgain(Feature feature) async => _states[feature] is FeatureOn;

  void _changed() => _changes.add(now);

  SmartFeature _feature(Feature f) => (
    feature: f,
    state: _states[f]!,
    downloadBytes: _sizes[f]!.download,
    installedBytes: _sizes[f]!.installed,
    licenceName: _licences[f]!.name,
    licenceText: _licences[f]!.text,
    needsConsent: _licences[f]!.needsConsent,
    consented: _consented.contains(f),
    lastFailure: _failures[f],
  );
}

/// The release's own sizes and licences, as the engine's catalog pins them.
const _sizes = {
  Feature.people: (download: 14969382, installed: 16140916),
  Feature.photoSearch: (download: 94098316, installed: 94098316),
};

const _licences = {
  Feature.people: (
    name: 'InsightFace: non-commercial research only',
    text:
        'The training data containing the annotation (and the models trained with these data) are available for '
        'non-commercial research purposes only.',
    needsConsent: true,
  ),
  Feature.photoSearch: (
    name: 'Apache License 2.0',
    text: 'SigLIP by Google, converted to ONNX by Xenova. Licensed under the Apache License, Version 2.0.',
    needsConsent: false,
  ),
};
