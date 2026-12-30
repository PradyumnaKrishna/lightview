// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';
import 'dart:typed_data';

import '../../domain/models/library_day.dart';
import '../../domain/models/library_status.dart';
import '../../domain/models/media_item.dart';
import '../../domain/models/scope.dart';
import '../../domain/models/search_query.dart';
import '../../domain/models/selection_summary.dart';
import '../../domain/models/trash_move.dart';
import 'clients.dart';
import 'pigeon/library.g.dart' as pigeon;
import 'pigeon/status.g.dart' as pigeon;

/// Each stream is one channel the host serves to one listener: a provider.
class PigeonLibrary implements LibraryClient {
  PigeonLibrary([pigeon.LibraryApi? api]) : _library = api ?? pigeon.LibraryApi();

  final pigeon.LibraryApi _library;

  @override
  Future<int> moveToTrash(Set<String> ids, TrashMove move) => _library.moveToTrash(ids.toList(), switch (move) {
    TrashMove.toTrash => pigeon.TrashMoveMessage.toTrash,
    TrashMove.restore => pigeon.TrashMoveMessage.restore,
    TrashMove.delete => pigeon.TrashMoveMessage.delete,
  });

  @override
  Future<List<MediaItem>> trashed() async => [for (final m in await _library.trashed()) _item(m)];

  @override
  Future<Uint8List?> phoneThumbnail(String itemId, int side) => _library.phoneThumbnail(itemId, side);

  @override
  Future<Uint8List?> trashedPhoto(String itemId) => _library.trashedPhoto(itemId);

  @override
  Stream<LibraryStatus> status() => pigeon.status().map(
    (m) => LibraryStatus(
      state: switch (m.state) {
        pigeon.SyncStateMessage.signedOut => SyncState.signedOut,
        pigeon.SyncStateMessage.paused => SyncState.paused,
        pigeon.SyncStateMessage.storageLow => SyncState.storageLow,
        pigeon.SyncStateMessage.checking => SyncState.checking,
        pigeon.SyncStateMessage.readingDetails => SyncState.readingDetails,
        pigeon.SyncStateMessage.downloadingPreviews => SyncState.downloadingPreviews,
        pigeon.SyncStateMessage.waiting => SyncState.waiting,
        pigeon.SyncStateMessage.upToDate => SyncState.upToDate,
      },
      detailsLeft: m.detailsLeft,
      previewsLeft: m.previewsLeft,
      thumbnailsLeft: m.thumbnailsLeft,
      tilesWaiting: m.tilesWaiting,
      lastCheck: _time(m.lastCheck),
      nextCheck: _time(m.nextCheck),
      usedTodayBytes: m.usedTodayBytes,
      waitingFor: switch (m.waitingFor) {
        pigeon.WaitReasonMessage.charger => WaitReason.charging,
        pigeon.WaitReasonMessage.wifi => WaitReason.wifi,
        pigeon.WaitReasonMessage.dailyLimit => WaitReason.dailyLimit,
        null => null,
      },
      needsOwner: m.needsOwner,
      libraryGeneration: m.libraryGeneration,
      running: switch (m.running) {
        final stage? => _stage(stage),
        null => null,
      },
      active: {for (final s in m.active) _stage(s)},
      stages: [for (final s in m.stages) (stage: _stage(s.stage), left: s.left, waiting: _wait(s.waiting))],
      network: switch (m.network) {
        pigeon.NetworkMessage.unmetered => NetworkClass.unmetered,
        pigeon.NetworkMessage.metered => NetworkClass.metered,
        pigeon.NetworkMessage.offline => NetworkClass.offline,
      },
    ),
  );

  static Stage _stage(pigeon.StageMessage s) => switch (s) {
    pigeon.StageMessage.keys => Stage.keys,
    pigeon.StageMessage.choices => Stage.choices,
    pigeon.StageMessage.walk => Stage.walk,
    pigeon.StageMessage.fetchDetails => Stage.fetchDetails,
    pigeon.StageMessage.fetchPreviews => Stage.fetchPreviews,
    pigeon.StageMessage.details => Stage.details,
    pigeon.StageMessage.derive => Stage.derive,
    pigeon.StageMessage.previews => Stage.previews,
    pigeon.StageMessage.upload => Stage.upload,
    pigeon.StageMessage.copy => Stage.copy,
    pigeon.StageMessage.analysis => Stage.analysis,
    pigeon.StageMessage.tidy => Stage.tidy,
  };

  static StageWait? _wait(pigeon.WaitMessage? w) => switch (w) {
    pigeon.WaitMessage.paused => StageWait.paused,
    pigeon.WaitMessage.signedOut => StageWait.signedOut,
    pigeon.WaitMessage.storageLow => StageWait.storageLow,
    pigeon.WaitMessage.batteryLow => StageWait.batteryLow,
    pigeon.WaitMessage.batterySaver => StageWait.batterySaver,
    pigeon.WaitMessage.offline => StageWait.offline,
    pigeon.WaitMessage.wifi => StageWait.wifi,
    pigeon.WaitMessage.charger => StageWait.charger,
    pigeon.WaitMessage.dailyLimit => StageWait.dailyLimit,
    pigeon.WaitMessage.needsPassphrase => StageWait.needsPassphrase,
    pigeon.WaitMessage.systemJob => StageWait.systemJob,
    pigeon.WaitMessage.memory => StageWait.memory,
    pigeon.WaitMessage.hot => StageWait.hot,
    null => null,
  };

  @override
  Future<List<LibraryDay>> newestDays(int items) async => [
    for (final d in await _library.newestDays(items)) (day: _day(d.epochDay), count: d.count, signature: d.signature),
  ];

  @override
  Future<List<LibraryDay>> days(LibraryScope scope) async => [
    for (final d in await _library.days(_query(scope))) (day: _day(d.epochDay), count: d.count, signature: d.signature),
  ];

  @override
  Future<List<MediaItem>> itemsBetween(LibraryScope scope, DateTime from, DateTime until) async => [
    for (final m in await _library.between(_query(scope), _epochDay(from), _epochDay(until))) _item(m),
  ];

  @override
  Future<List<MediaItem>> itemsOf(List<String> ids, {Set<SearchCollection> within = const {}}) async => [
    if (ids.isNotEmpty)
      for (final m in await _library.itemsOf(
        ids,
        within.contains(SearchCollection.archive),
        within.contains(SearchCollection.trash),
      ))
        _item(m),
  ];

  static MediaItem _item(pigeon.ItemMessage m) => MediaItem(
    id: m.id,
    kind: m.isVideo ? MediaKind.video : MediaKind.photo,
    capturedAt: DateTime.fromMillisecondsSinceEpoch(m.capturedAt, isUtc: true),
    width: m.width,
    height: m.height,
    duration: m.durationMs == null ? null : Duration(milliseconds: m.durationMs!),
    isFavorite: m.isFavorite,
    isMotionPhoto: m.isMotionPhoto,
    isLivePhoto: m.isLivePhoto,
    isMarkable: m.markable,
    thumbnailPath: m.thumbnailPath,
    onPhone: m.onPhone,
    isArchived: m.archived,
    trashedUntil: _time(m.trashedUntil),
  );

  @override
  Future<SelectionSummary?> summary(Set<String> ids) async {
    if (ids.isEmpty) return null;
    final s = await _library.summary(ids.toList());
    if (s.count == 0) return null;
    return SelectionSummary(
      count: s.count,
      bytes: s.bytes,
      favorites: s.favorites,
      onPhone: s.onPhone,
      archived: s.archived,
      trashed: s.trashed,
    );
  }

  static pigeon.ItemQueryMessage _query(LibraryScope scope) => switch (scope) {
    TimelineScope() => pigeon.TimelineQueryMessage(),
    FavoritesScope() => pigeon.FavoritesQueryMessage(),
    ArchivedScope() => pigeon.ArchivedQueryMessage(),
    HiddenScope() => pigeon.HiddenQueryMessage(),
    FolderScope(:final sourceId, :final path) => pigeon.FolderQueryMessage(sourceId: sourceId, path: path),
    PersonScope(:final id) => pigeon.PersonQueryMessage(id: id),
  };

  /// Days travel as epoch days of wall-clock dates held in UTC fields.
  static int _epochDay(DateTime day) =>
      DateTime.utc(day.year, day.month, day.day).millisecondsSinceEpoch ~/ Duration.millisecondsPerDay;

  static DateTime _day(int epochDay) =>
      DateTime.fromMillisecondsSinceEpoch(epochDay * Duration.millisecondsPerDay, isUtc: true);

  static DateTime? _time(int? millis) => millis == null ? null : DateTime.fromMillisecondsSinceEpoch(millis);
}
