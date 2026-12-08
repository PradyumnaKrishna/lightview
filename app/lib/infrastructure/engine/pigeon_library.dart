// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import '../../domain/models/album.dart';
import '../../domain/models/library_day.dart';
import '../../domain/models/library_status.dart';
import '../../domain/models/media_item.dart';
import '../../domain/models/photo_search.dart';
import '../../domain/models/scope.dart';
import '../../domain/models/search_query.dart';
import '../../domain/models/selection_summary.dart';
import 'clients.dart';
import 'pigeon/library.g.dart' as pigeon;
import 'pigeon/status.g.dart' as pigeon;

/// Each stream is one channel the host serves to one listener: a provider.
class PigeonLibrary implements LibraryClient {
  PigeonLibrary([pigeon.LibraryApi? api]) : _library = api ?? pigeon.LibraryApi();

  final pigeon.LibraryApi _library;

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
    pigeon.StageMessage.local => Stage.local,
    pigeon.StageMessage.previews => Stage.previews,
    pigeon.StageMessage.upload => Stage.upload,
    pigeon.StageMessage.copy => Stage.copy,
    pigeon.StageMessage.analysis => Stage.analysis,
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
  Future<List<LibraryDay>> days(Scope scope) async => [
    // The library's root folder holds no items of its own here: its children are library folders.
    if (!(scope.kind == ScopeKind.folder && scope.key!.isEmpty))
      for (final d in await _library.days(_scope(scope)))
        (day: _day(d.epochDay), count: d.count, signature: d.signature),
  ];

  @override
  Future<List<MediaItem>> itemsBetween(Scope scope, DateTime from, DateTime until) async => [
    for (final m in await _library.between(_scope(scope), _epochDay(from), _epochDay(until))) _item(m),
  ];

  @override
  Future<PhotoSearchOutcome> photoSearch(SearchQuery query) async {
    final m = await _library.photoSearch(_search(query));
    return switch (m.unavailable) {
      null => PhotoSearchResults(m.items, m.indexingLeft),
      final why => PhotoSearchNotAvailable(switch (why) {
        pigeon.PhotoSearchUnavailableMessage.off => PhotoSearchUnavailable.off,
        pigeon.PhotoSearchUnavailableMessage.needsDownload => PhotoSearchUnavailable.needsDownload,
        pigeon.PhotoSearchUnavailableMessage.downloading => PhotoSearchUnavailable.downloading,
        pigeon.PhotoSearchUnavailableMessage.cantLoad => PhotoSearchUnavailable.cantLoad,
      }),
    };
  }

  @override
  Future<List<MediaItem>> itemsOf(List<String> ids) async => [
    if (ids.isNotEmpty)
      for (final m in await _library.itemsOf(ids)) _item(m),
  ];

  @override
  void prepareSearch() => unawaited(_library.prepareSearch());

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
  );

  @override
  Future<List<AlbumSummary>> albums() async => [
    for (final a in await _library.albums()) AlbumSummary(id: a.id, name: a.name, count: a.count, coverId: a.coverId),
  ];

  @override
  Future<List<Facet>> places() async => [for (final f in await _library.places()) (name: f.name, count: f.count)];

  @override
  Future<List<Facet>> cameras() async => [for (final f in await _library.cameras()) (name: f.name, count: f.count)];

  @override
  Future<List<int>> years() => _library.years();

  static pigeon.FolderKeyMessage _folder(String key) {
    final colon = key.indexOf(':');
    return pigeon.FolderKeyMessage(sourceId: int.parse(key.substring(0, colon)), path: key.substring(colon + 1));
  }

  @override
  Future<SelectionSummary?> summary(Set<String> ids) async {
    if (ids.isEmpty) return null;
    final s = await _library.summary(ids.toList());
    if (s.count == 0) return null;
    return SelectionSummary(
      count: s.count,
      photos: s.count - s.videos,
      videos: s.videos,
      bytes: s.bytes,
      favorites: s.favorites,
      days: switch ((s.firstDay, s.lastDay)) {
        (final first?, final last?) => (first: _day(first), last: _day(last)),
        _ => null,
      },
    );
  }

  static pigeon.ScopeMessage _scope(Scope scope) => switch (scope.kind) {
    ScopeKind.timeline => pigeon.ScopeMessage(kind: pigeon.ScopeKind.timeline),
    ScopeKind.favorites => pigeon.ScopeMessage(kind: pigeon.ScopeKind.favorites),
    ScopeKind.archived => pigeon.ScopeMessage(kind: pigeon.ScopeKind.archived),
    ScopeKind.hidden => pigeon.ScopeMessage(kind: pigeon.ScopeKind.hidden),
    ScopeKind.album => pigeon.ScopeMessage(kind: pigeon.ScopeKind.album, albumId: scope.key),
    ScopeKind.folder => pigeon.ScopeMessage(kind: pigeon.ScopeKind.folder, folder: _folder(scope.key!)),
    ScopeKind.person => pigeon.ScopeMessage(kind: pigeon.ScopeKind.person, personId: scope.key),
    ScopeKind.search => pigeon.ScopeMessage(
      kind: pigeon.ScopeKind.search,
      search: _search(SearchQuery.decode(scope.key!)),
    ),
    ScopeKind.ranked => throw ArgumentError.value(scope, 'scope', 'read with itemsOf'),
  };

  static pigeon.SearchMessage _search(SearchQuery q) => pigeon.SearchMessage(
    words: q.words,
    place: q.place,
    camera: q.camera,
    fromDay: q.from == null ? null : _epochDay(q.from!),
    untilDay: q.until == null ? null : _epochDay(q.until!),
    types: [
      for (final t in q.types)
        switch (t) {
          SearchType.photos => pigeon.MediaTypeMessage.photos,
          SearchType.videos => pigeon.MediaTypeMessage.videos,
          SearchType.motionPhotos => pigeon.MediaTypeMessage.motionPhotos,
          SearchType.livePhotos => pigeon.MediaTypeMessage.livePhotos,
          SearchType.raw => pigeon.MediaTypeMessage.raw,
          SearchType.screenshots => pigeon.MediaTypeMessage.screenshots,
          SearchType.panoramas => pigeon.MediaTypeMessage.panoramas,
        },
    ],
    people: q.people.toList(),
  );

  /// Days travel as epoch days of wall-clock dates held in UTC fields.
  static int _epochDay(DateTime day) =>
      DateTime.utc(day.year, day.month, day.day).millisecondsSinceEpoch ~/ Duration.millisecondsPerDay;

  static DateTime _day(int epochDay) =>
      DateTime.fromMillisecondsSinceEpoch(epochDay * Duration.millisecondsPerDay, isUtc: true);

  static DateTime? _time(int? millis) => millis == null ? null : DateTime.fromMillisecondsSinceEpoch(millis);
}
