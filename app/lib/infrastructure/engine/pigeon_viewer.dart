// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/opened.dart';
import 'clients.dart';
import 'pigeon/viewer.g.dart' as pigeon;

/// Opening items over contract v2.
class PigeonViewer implements ViewerClient {
  /// [api] is the generated one; tests pass a fake.
  PigeonViewer([pigeon.ViewerApi? api]) : _viewer = api ?? pigeon.ViewerApi();

  final pigeon.ViewerApi _viewer;

  @override
  Future<Opened> viewOriginal(String itemId) async => _opened(await _viewer.viewOriginal(itemId));

  @override
  Future<({int done, int notDone})> save(Set<String> ids) async {
    final m = await _viewer.save(ids.toList());
    return (done: m.done, notDone: m.notDone);
  }

  @override
  Future<({int done, int notDone})> share(Set<String> ids, {required bool originals}) async {
    final m = await _viewer.share(ids.toList(), originals);
    return (done: m.done, notDone: m.notDone);
  }

  @override
  Future<Opened> open(String itemId) async => _opened(await _viewer.open(itemId));

  static Opened _opened(pigeon.OpenedMessage m) => switch (m) {
    pigeon.OpenedPhotoMessage(:final path, :final width, :final height) => OpenedPhoto(
      path: path,
      width: width,
      height: height,
    ),
    pigeon.OpenedVideoMessage(:final uri, :final posterPath) => OpenedVideo(uri: uri, posterPath: posterPath),
    pigeon.NotOpenedMessage(:final reason) => NotOpened(switch (reason) {
      pigeon.NotOpenedReason.waitingForWifi => NotOpenedReason.waitingForWifi,
      pigeon.NotOpenedReason.undecodable => NotOpenedReason.undecodable,
      pigeon.NotOpenedReason.noAccess => NotOpenedReason.noAccess,
      pigeon.NotOpenedReason.unavailable => NotOpenedReason.unavailable,
      pigeon.NotOpenedReason.gone => NotOpenedReason.gone,
    }),
  };
}
