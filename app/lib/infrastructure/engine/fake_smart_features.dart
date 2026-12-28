// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import '../../domain/models/smart_features.dart';
import 'clients.dart';

class FakeSmartFeatures implements SmartFeaturesClient {
  FakeSmartFeatures({this.steps = 5, this.stepTime = const Duration(milliseconds: 300)});

  final int steps;
  final Duration stepTime;

  /// Fails once, then clears.
  DownloadFailure? failNext;

  /// As the engine: the feature's own files install and it is on, lacking the add-on. Fails
  /// once, then clears.
  DownloadFailure? failAddOnNext;

  final _lacking = <Feature>{};

  final _states = <Feature, FeatureState>{for (final f in Feature.values) f: const FeatureOff()};
  final _failures = <Feature, DownloadFailure>{};
  final _cancelled = <Feature>{};
  final _changes = StreamController<List<SmartFeature>>.broadcast();

  List<SmartFeature> get now => [for (final f in Feature.values) _feature(f)];

  bool get peopleOn => _states[Feature.people] is FeatureOn;

  bool get photoSearchReady =>
      _states[Feature.photoSearch] is FeatureOn &&
      !_lacking.contains(Feature.photoSearch) &&
      !_indexed.containsKey(Feature.photoSearch);

  /// The percent of photos a feature's first pass has looked at, while it isn't over.
  final _indexed = <Feature, int>{};

  /// Puts [feature] straight into [state], [lacking] its add-on (Photo search's text pack), its first pass at
  /// [indexed] percent or over.
  void set(Feature feature, FeatureState state, {bool lacking = false, int? indexed}) {
    _states[feature] = state;
    if (indexed == null) {
      _indexed.remove(feature);
    } else {
      _indexed[feature] = indexed;
    }
    if (lacking) {
      _lacking.add(feature);
    } else {
      _lacking.remove(feature);
    }
    _changed();
  }

  int bytesOnPhone(Feature feature) => _states[feature] is FeatureOn ? _installed(feature) : 0;

  int _installed(Feature f) => _sizes[f]!.installed - (_lacking.contains(f) ? _addOnBytes[f]! : 0);

  @override
  Stream<List<SmartFeature>> features() async* {
    yield now;
    yield* _changes.stream;
  }

  @override
  Future<void> download(Feature feature) async {
    if (_states[feature] is FeatureDownloading) return;
    final total = _lacking.contains(feature) ? _addOnBytes[feature]! : _sizes[feature]!.download;
    _failures.remove(feature);
    _cancelled.remove(feature);
    for (var i = 0; i <= steps; i++) {
      if (_cancelled.remove(feature)) {
        _states[feature] = _lacking.contains(feature) ? const FeatureOn() : const FeatureOff();
        _changed();
        return;
      }
      _states[feature] = FeatureDownloading(total * i ~/ steps, total);
      _changed();
      if (i < steps) await Future<void>.delayed(stepTime);
    }
    if (failAddOnNext case final failure? when _addOnBytes.containsKey(feature)) {
      failAddOnNext = null;
      _failures[feature] = failure;
      _lacking.add(feature);
      _states[feature] = const FeatureOn();
      _changed();
      return;
    }
    if (failNext case final failure?) {
      failNext = null;
      _failures[feature] = failure;
      _states[feature] = _lacking.contains(feature) ? const FeatureOn() : const FeatureOff();
      _changed();
      return;
    }
    _lacking.remove(feature);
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
    _lacking.remove(feature);
    _states[feature] = const FeatureOff();
    _changed();
    return true;
  }

  void _changed() => _changes.add(now);

  SmartFeature _feature(Feature f) => (
    feature: f,
    state: _states[f]!,
    downloadBytes: _sizes[f]!.download,
    installedBytes: _installed(f),
    missingBytes: _lacking.contains(f) ? _addOnBytes[f]! : 0,
    missingFiles: _lacking.contains(f) ? 1 : 0,
    left: 100 - (_indexed[f] ?? 100),
    total: _indexed.containsKey(f) ? 100 : 0,
    firstPassDone: !_indexed.containsKey(f),
    licences: _licences[f]!,
    lastFailure: _failures[f],
  );
}

const _sizes = {
  Feature.people: (download: 27303727, installed: 27303727),
  Feature.photoSearch: (download: 185437744 + _textPackBytes, installed: 185437744 + _textPackBytes),
};

const _textPackBytes = 448100000;

/// Photo search's is its text pack, which a phone from before it lacks.
const _addOnBytes = {Feature.photoSearch: _textPackBytes};

const _licences = {
  Feature.people: [
    (
      name: 'GPL-3.0 and MIT',
      text:
          'YOLO5Face by deepcam-cn, licensed under the GNU General Public License, version 3. '
          'GhostFaceNets by Mohamad Alansari and others, licensed under the MIT License. '
          'Both converted to ONNX by Light View.',
    ),
  ],
  Feature.photoSearch: [
    (
      name: 'Apache License 2.0',
      text:
          'SigLIP 2 by Google, converted to LiteRT by litert-community. Licensed under the Apache License, '
          'Version 2.0.',
    ),
    (
      name: 'Apache License 2.0',
      text:
          'SigLIP 2 and its tokenizer by Google, the text tower converted to ONNX by onnx-community. Licensed under '
          'the Apache License, Version 2.0.',
    ),
  ],
};
