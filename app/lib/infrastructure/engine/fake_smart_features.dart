// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import '../../domain/models/photo_search.dart';
import '../../domain/models/smart_features.dart';
import 'clients.dart';

class FakeSmartFeatures implements SmartFeaturesClient {
  FakeSmartFeatures({this.steps = 5, this.stepTime = const Duration(milliseconds: 300), this.offered = true});

  final int steps;
  final Duration stepTime;
  final bool offered;

  /// Fails once, then clears.
  DownloadFailure? failNext;

  /// As the engine: the feature's own files install and it is on, lacking the add-on. Fails
  /// once, then clears.
  DownloadFailure? failAddOnNext;

  final _lacking = <Feature>{};

  final _states = <Feature, FeatureState>{for (final f in Feature.values) f: const FeatureOff()};
  final _consented = <Feature>{};
  final _failures = <Feature, DownloadFailure>{};
  final _cancelled = <Feature>{};
  final _changes = StreamController<List<SmartFeature>>.broadcast();

  var _mode = PeopleMode.standard;
  ModeChange? _modeChange;
  var _modeCancelled = false;

  List<SmartFeature> get now => [for (final f in Feature.values) _feature(f)];

  bool get peopleOn => _states[Feature.people] is FeatureOn;

  PhotoSearchUnavailable? get photoSearchUnavailable => switch (_states[Feature.photoSearch]!) {
    FeatureOff() => PhotoSearchUnavailable.off,
    FeatureDownloading() => PhotoSearchUnavailable.downloading,
    FeatureCantLoad() => PhotoSearchUnavailable.cantLoad,
    FeatureOn() when _lacking.contains(Feature.photoSearch) => PhotoSearchUnavailable.needsDownload,
    FeatureOn() => null,
  };

  /// Puts [feature] straight into [state], [lacking] its add-on (Photo search's text pack).
  void set(Feature feature, FeatureState state, {bool lacking = false}) {
    _states[feature] = state;
    if (lacking) {
      _lacking.add(feature);
    } else {
      _lacking.remove(feature);
    }
    _changed();
  }

  int bytesOnPhone(Feature feature) => _states[feature] is FeatureOn ? _installed(feature) : 0;

  int _installed(Feature f) =>
      _sizes[f]!.installed -
      (_lacking.contains(f) ? _addOnBytes[f]! : 0) +
      (f == Feature.people && _mode == PeopleMode.mostAccurate ? _accurateInstalledBytes : 0);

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
    if (_licences[feature]!.any((l) => l.needsConsent) && !_consented.contains(feature)) return;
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
    if (feature == Feature.people && _modeChange is ModeDownloading) _modeCancelled = true;
  }

  @override
  Future<ModeOutcome> setMode(PeopleMode mode) async {
    if (_states[Feature.people] is FeatureDownloading || _modeChange is ModeDownloading) return ModeOutcome.busy;
    if (mode == PeopleMode.standard) {
      _mode = mode;
      _modeChange = null;
      _changed();
      return ModeOutcome.done;
    }
    if (!offered) return ModeOutcome.notOffered;
    if (_states[Feature.people] is! FeatureOn) return ModeOutcome.notOn;
    if (_mode == mode) return ModeOutcome.done;
    _modeCancelled = false;
    for (var i = 0; i <= steps; i++) {
      if (_modeCancelled) {
        _modeCancelled = false;
        _modeChange = null;
        _changed();
        return ModeOutcome.cancelled;
      }
      _modeChange = ModeDownloading(mode, _accurateBytes * i ~/ steps, _accurateBytes);
      _changed();
      if (i < steps) await Future<void>.delayed(stepTime);
    }
    if (failNext case final failure?) {
      failNext = null;
      _modeChange = ModeFailed(mode, failure);
      _changed();
      return ModeOutcome.failed;
    }
    _mode = mode;
    _modeChange = ModeSwitching(mode, 3120, 4800);
    _changed();
    return ModeOutcome.done;
  }

  @override
  Future<bool> remove(Feature feature) async {
    if (_states[feature] is FeatureDownloading) return false;
    if (feature == Feature.people) {
      if (_modeChange is ModeDownloading) return false;
      _mode = PeopleMode.standard;
      _modeChange = null;
    }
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
    left: 0,
    total: 0,
    firstPassDone: true,
    licences: [for (final l in _licences[f]!) (name: l.name, text: l.text)],
    needsConsent: _licences[f]!.any((l) => l.needsConsent),
    consented: _consented.contains(f),
    lastFailure: _failures[f],
    mode: f == Feature.people ? _mode : null,
    offered: f == Feature.people && offered,
    accurateBytes: f == Feature.people ? _accurateBytes : 0,
    accurateSeconds: f == Feature.people && offered ? _accurateSeconds : 0,
    modeChange: f == Feature.people ? _modeChange : null,
  );
}

const _sizes = {
  Feature.people: (download: 18021066, installed: 19432925),
  Feature.photoSearch: (download: 185437744 + _textPackBytes, installed: 185437744 + _textPackBytes),
};

const _textPackBytes = 448100000;

/// Photo search's is its text pack, which a phone from before it lacks.
const _addOnBytes = {Feature.people: 3051684, Feature.photoSearch: _textPackBytes};

const _accurateBytes = 176100000;
const _accurateInstalledBytes = 181400000;

const _accurateSeconds = 40000;

const _licences = {
  Feature.people: [
    (
      name: 'InsightFace: non-commercial research only',
      text:
          'The training data containing the annotation (and the models trained with these data) are available for '
          'non-commercial research purposes only.',
      needsConsent: true,
    ),
  ],
  Feature.photoSearch: [
    (
      name: 'Apache License 2.0',
      text:
          'SigLIP 2 by Google, converted to LiteRT by litert-community. Licensed under the Apache License, '
          'Version 2.0.',
      needsConsent: false,
    ),
    (
      name: 'Apache License 2.0',
      text:
          'SigLIP 2 and its tokenizer by Google, the text tower converted to ONNX by onnx-community. Licensed under '
          'the Apache License, Version 2.0.',
      needsConsent: false,
    ),
  ],
};
