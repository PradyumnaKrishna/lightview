// SPDX-License-Identifier: GPL-3.0-or-later
import '../../domain/models/export.dart';
import '../../domain/models/item_details.dart';
import '../../domain/models/opened.dart';
import '../../domain/models/viewer_item.dart';
import 'clients.dart';
import 'pigeon/viewer.g.dart' as pigeon;

class PigeonViewer implements ViewerClient {
  PigeonViewer([pigeon.ViewerApi? api]) : _viewer = api ?? pigeon.ViewerApi();

  final pigeon.ViewerApi _viewer;

  @override
  Future<Opened> viewOriginal(String itemId) async => _opened(await _viewer.viewOriginal(itemId));

  @override
  Future<ExportOutcome> save(Set<String> ids) async => _export(await _viewer.save(ids.toList()));

  @override
  Future<ExportOutcome> share(Set<String> ids, {required bool originals}) async =>
      _export(await _viewer.share(ids.toList(), originals));

  @override
  Future<void> cancelExport() => _viewer.cancelExport();

  @override
  Stream<ExportProgress> exportProgress() => pigeon.exportProgress().map(
    (m) => (saving: m.saving, file: m.file, files: m.files, bytes: m.bytes, totalBytes: m.totalBytes),
  );

  @override
  Future<ViewerItem> open(String itemId, {bool fetch = true}) async {
    final m = await _viewer.open(itemId, fetch);
    final details = m.details;
    return (
      opened: _opened(m.opened),
      details: details == null ? null : _details(details),
      faces: m.faces == null
          ? null
          : [
              for (final f in m.faces!)
                (
                  face: (itemId: itemId, key: f.key, x0: f.x0, y0: f.y0, x1: f.x1, y1: f.y1),
                  personId: f.personId,
                  name: f.name,
                  atBack: f.atBack,
                ),
            ],
    );
  }

  static ItemDetails _details(pigeon.ItemDetailsMessage m) => ItemDetails(
    name: m.name,
    folderId: m.folderId,
    folderPath: m.folderPath,
    sizeBytes: m.sizeBytes,
    mimeType: m.mimeType,
    isVideo: m.isVideo,
    takenAt: DateTime.fromMillisecondsSinceEpoch(m.takenAt, isUtc: true),
    utcOffset: m.utcOffsetMinutes == null ? null : Duration(minutes: m.utcOffsetMinutes!),
    dateFromFile: m.dateFromFile,
    width: m.width,
    height: m.height,
    rotated: m.rotated,
    duration: m.durationMs == null ? null : Duration(milliseconds: m.durationMs!),
    camera: m.camera,
    lens: m.lens,
    fNumber: m.fNumber,
    exposureTime: m.exposureTime,
    iso: m.iso,
    focalLength: m.focalLength,
    place: m.city == null ? null : (city: m.city!, region: m.region, country: m.country),
    placeId: m.placeId,
    latitude: m.latitude,
    longitude: m.longitude,
    description: m.description,
    rating: m.rating,
    isMotionPhoto: m.isMotionPhoto,
    isLivePhoto: m.isLivePhoto,
    burstId: m.burstId,
    unreadable: switch (m.unreadable) {
      pigeon.UnreadableCauseMessage.headersTooLarge => UnreadableCause.headersTooLarge,
      pigeon.UnreadableCauseMessage.unknownFormat => UnreadableCause.unknownFormat,
      pigeon.UnreadableCauseMessage.damaged => UnreadableCause.damaged,
      null => null,
    },
    isFavorite: m.isFavorite,
    isArchived: m.isArchived,
    isHidden: m.isHidden,
    isMarkable: m.markable,
    onPhone: m.onPhone,
  );

  static ExportOutcome _export(pigeon.ExportMessage m) => ExportOutcome(
    done: m.done,
    cancelled: m.cancelled,
    notDone: [
      for (final reason in m.notDone)
        switch (reason) {
          pigeon.NotExportedMessage.hidden => NotExported.hidden,
          pigeon.NotExportedMessage.gone => NotExported.gone,
          pigeon.NotExportedMessage.waitingForWifi => NotExported.waitingForWifi,
          pigeon.NotExportedMessage.noPreview => NotExported.noPreview,
          pigeon.NotExportedMessage.offline => NotExported.offline,
          pigeon.NotExportedMessage.signedOut => NotExported.signedOut,
          pigeon.NotExportedMessage.noPermission => NotExported.noPermission,
          pigeon.NotExportedMessage.noSpace => NotExported.noSpace,
          pigeon.NotExportedMessage.unreadable => NotExported.unreadable,
          pigeon.NotExportedMessage.onPhone => NotExported.onPhone,
          pigeon.NotExportedMessage.unknown => NotExported.unknown,
        },
    ],
  );

  static Opened _opened(pigeon.OpenedMessage m) => switch (m) {
    pigeon.OpenedPhotoMessage(:final path, :final width, :final height, :final motionUri, :final originalBytes) =>
      OpenedPhoto(path: path, width: width, height: height, motionUri: motionUri, originalBytes: originalBytes),
    pigeon.OpenedVideoMessage(:final uri, :final posterPath) => OpenedVideo(uri: uri, posterPath: posterPath),
    pigeon.NotOpenedMessage(:final reason) => switch (reason) {
      pigeon.NotOpenedReason.notKept => const NotKept(),
      pigeon.NotOpenedReason.waitingForWifi => const NotOpened(NotOpenedReason.waitingForWifi),
      pigeon.NotOpenedReason.undecodable => const NotOpened(NotOpenedReason.undecodable),
      pigeon.NotOpenedReason.noAccess => const NotOpened(NotOpenedReason.noAccess),
      pigeon.NotOpenedReason.phoneNoAccess => const NotOpened(NotOpenedReason.phoneNoAccess),
      pigeon.NotOpenedReason.unavailable => const NotOpened(NotOpenedReason.unavailable),
      pigeon.NotOpenedReason.gone => const NotOpened(NotOpenedReason.gone),
      pigeon.NotOpenedReason.stopped => const NotOpened(NotOpenedReason.stopped),
      pigeon.NotOpenedReason.tooLarge => const NotOpened(NotOpenedReason.tooLarge),
    },
  };
}
