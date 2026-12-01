// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/models/album.dart';
import 'package:light_view/domain/models/export.dart';
import 'package:light_view/domain/models/opened.dart';
import 'package:light_view/domain/models/outcome.dart';
import 'package:light_view/domain/models/scope.dart';
import 'package:light_view/domain/models/search_query.dart';
import 'package:light_view/infrastructure/engine/cause.dart';
import 'package:light_view/infrastructure/engine/pigeon/backup.g.dart' as backup;
import 'package:light_view/infrastructure/engine/pigeon/choices.g.dart';
import 'package:light_view/infrastructure/engine/pigeon/device.g.dart' as device;
import 'package:light_view/infrastructure/engine/pigeon/health.g.dart' as health;
import 'package:light_view/infrastructure/engine/pigeon/library.g.dart';
import 'package:light_view/infrastructure/engine/pigeon/sources.g.dart' as sources;
import 'package:light_view/infrastructure/engine/pigeon/viewer.g.dart';
import 'package:light_view/infrastructure/engine/pigeon_choices.dart';
import 'package:light_view/infrastructure/engine/pigeon_library.dart';
import 'package:light_view/infrastructure/engine/pigeon_viewer.dart';

class _Host extends LibraryApi {
  final asked = <ScopeMessage>[];

  @override
  Future<List<DayMessage>> days(ScopeMessage scope) async {
    asked.add(scope);
    return [DayMessage(epochDay: 20000, count: 2, signature: 7)];
  }

  @override
  Future<List<ItemMessage>> between(ScopeMessage scope, int fromDay, int untilDay) async => [
    ItemMessage(
      id: 'a',
      isVideo: true,
      capturedAt: DateTime.utc(2024, 10, 4, 9, 30).millisecondsSinceEpoch,
      width: 1920,
      height: 1080,
      durationMs: 5000,
      isFavorite: true,
      markable: true,
      isMotionPhoto: false,
      isLivePhoto: false,
      thumbnailPath: '/thumbs/a.webp',
    ),
  ];

  @override
  Future<List<AlbumMessage>> albums() async => [];

  @override
  Future<List<FacetMessage>> places() async => [];

  @override
  Future<List<FacetMessage>> cameras() async => [];

  @override
  Future<List<int>> years() async => [];

  @override
  Future<SummaryMessage> summary(List<String> ids) async => SummaryMessage(count: 0, videos: 0, bytes: 0, favorites: 0);
}

class _Choices extends ChoicesApi {
  @override
  Future<CreatedAlbumMessage> createAlbum(String name) async =>
      CreatedAlbumMessage(outcome: AlbumOutcome.done, albumId: 'new');

  @override
  Future<AlbumOutcome> renameAlbum(String albumId, String name) async => AlbumOutcome.notFound;
}

class _Viewer extends ViewerApi {
  @override
  Future<ViewerItemMessage> open(String itemId, bool fetch) async => ViewerItemMessage(
    opened: OpenedPhotoMessage(path: '/$itemId.jpg', width: 1080, height: 1440, originalBytes: 6200000),
  );

  @override
  Future<ExportMessage> share(List<String> itemIds, bool originals) async =>
      ExportMessage(done: 1, notDone: [NotExportedMessage.offline], cancelled: false);
}

void main() {
  late _Host host;
  late PigeonLibrary engine;

  setUp(() {
    host = _Host();
    engine = PigeonLibrary(host);
  });

  test('every contract file\'s causes reach the app as the same causes', () {
    for (final values in [
      backup.CauseMessage.values,
      device.CauseMessage.values,
      health.CauseMessage.values,
      sources.CauseMessage.values,
    ]) {
      expect(values.map(causeOf), Cause.values);
    }
  });

  test('days and tiles keep their wall-clock dates and times across the bridge', () async {
    final days = await engine.days(timelineScope);
    expect(days.single.day, DateTime.utc(2024, 10, 4));
    final item = (await engine.itemsBetween(
      timelineScope,
      DateTime.utc(2024, 10, 4),
      DateTime.utc(2024, 10, 5),
    )).single;
    expect(item.capturedAt, DateTime.utc(2024, 10, 4, 9, 30));
  });

  test('a search scope reaches the engine as its words and filters', () async {
    final query = SearchQuery(
      words: 'goa beach',
      place: 'Panaji',
      from: DateTime.utc(2024, 3, 1),
      types: const {SearchType.videos},
    );

    await engine.days(searchScope(query));

    final sent = host.asked.single.search!;
    expect((sent.words, sent.place), ('goa beach', 'Panaji'));
    expect(sent.types, [MediaTypeMessage.videos]);
    expect(sent.fromDay, DateTime.utc(2024, 3, 1).millisecondsSinceEpoch ~/ Duration.millisecondsPerDay);
  });

  test('renaming an album deleted meanwhile says it is gone, not done', () async {
    expect(await PigeonChoices(_Choices()).renameAlbum('a1', 'Goa'), AlbumChange.gone);
  });

  test('a photo opens at its preview\'s size, which the catalog may not know yet', () async {
    final opened = (await PigeonViewer(_Viewer()).open('p1')).opened;

    expect(opened, isA<OpenedPhoto>().having((p) => (p.width, p.height), 'size', (1080, 1440)));
  });

  test('a share says why each item that didn\'t go was left out', () async {
    final outcome = await PigeonViewer(_Viewer()).share({'a', 'b'}, originals: true);

    expect(outcome.notDone, [NotExported.offline]);
  });
}
