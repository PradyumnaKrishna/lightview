// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:io';

import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/models/export.dart';
import 'package:light_view/domain/models/opened.dart';
import 'package:light_view/domain/models/outcome.dart';
import 'package:light_view/domain/models/photo_search.dart';
import 'package:light_view/domain/models/scope.dart';
import 'package:light_view/domain/models/search_query.dart';
import 'package:light_view/infrastructure/engine/cause.dart';
import 'package:light_view/infrastructure/engine/pigeon/accounts.g.dart' as accounts;
import 'package:light_view/infrastructure/engine/pigeon/backup.g.dart' as backup;
import 'package:light_view/infrastructure/engine/pigeon/device.g.dart' as device;
import 'package:light_view/infrastructure/engine/pigeon/health.g.dart' as health;
import 'package:light_view/infrastructure/engine/pigeon/library.g.dart';
import 'package:light_view/infrastructure/engine/pigeon/search.g.dart' as search_api;
import 'package:light_view/infrastructure/engine/pigeon/sources.g.dart' as sources;
import 'package:light_view/infrastructure/engine/pigeon/viewer.g.dart';
import 'package:light_view/infrastructure/engine/pigeon_library.dart';
import 'package:light_view/infrastructure/engine/pigeon_search.dart';
import 'package:light_view/infrastructure/engine/pigeon_viewer.dart';

class _Host extends LibraryApi {
  @override
  Future<List<DayMessage>> days(ItemQueryMessage query) async => [DayMessage(epochDay: 20000, count: 2, signature: 7)];

  @override
  Future<List<ItemMessage>> between(ItemQueryMessage query, int fromDay, int untilDay) async => [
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
      onPhone: false,
      archived: false,
    ),
  ];
}

class _Search extends search_api.SearchApi {
  final asked = <List<search_api.ClauseMessage>>[];

  /// Its next answer; null fails the call, as a broken bridge does.
  search_api.SearchAnswerMessage? answer;

  @override
  Future<search_api.SearchAnswerMessage> search(search_api.SearchRequestMessage request) async =>
      answer ?? (throw PlatformException(code: 'channel-error'));

  @override
  Future<List<search_api.SuggestionMessage>> suggest(String text) async =>
      throw PlatformException(code: 'channel-error');

  @override
  Future<List<search_api.SearchDayMessage>> days(List<search_api.ClauseMessage> clauses) async {
    asked.add(clauses);
    return [];
  }
}

class _Viewer extends ViewerApi {
  @override
  Future<ViewerItemMessage> open(String itemId, bool fetch) async => ViewerItemMessage(
    opened: OpenedPhotoMessage(path: '/$itemId.jpg', width: 1080, height: 1440, originalBytes: 6200000),
    details: ItemDetailsMessage(
      name: '$itemId.jpg',
      folderId: 1,
      folderPath: 'DCIM/Camera',
      sizeBytes: 6200000,
      isVideo: false,
      takenAt: DateTime.utc(2024, 10, 4, 9, 30).millisecondsSinceEpoch,
      dateFromFile: false,
      rotated: false,
      isMotionPhoto: false,
      isLivePhoto: false,
      isFavorite: false,
      isArchived: false,
      isHidden: false,
      markable: true,
      onPhone: true,
    ),
  );

  @override
  Future<ExportMessage> share(List<String> itemIds, bool originals) async =>
      ExportMessage(done: 1, notDone: [NotExportedMessage.offline], cancelled: false);
}

void main() {
  late _Search host;
  late PigeonSearch engine;

  setUp(() {
    host = _Search();
    engine = PigeonSearch(host);
  });

  test('every contract file\'s causes reach the app as the same causes', () {
    for (final values in [
      backup.CauseMessage.values,
      device.CauseMessage.values,
      health.CauseMessage.values,
      sources.CauseMessage.values,
      accounts.CauseMessage.values,
    ]) {
      expect(values.map(causeOf), Cause.values);
    }
  });

  test('days and tiles keep their wall-clock dates and times across the bridge', () async {
    final library = PigeonLibrary(_Host());
    final days = await library.days(timelineScope);
    expect(days.single.day, DateTime.utc(2024, 10, 4));
    final item = (await library.itemsBetween(
      timelineScope,
      DateTime.utc(2024, 10, 4),
      DateTime.utc(2024, 10, 5),
    )).single;
    expect(item.capturedAt, DateTime.utc(2024, 10, 4, 9, 30));
  });

  test('a search by date reaches the engine as its clauses', () async {
    final chosen = [
      Clause.of(const PlaceFilter('p1')),
      Clause([DaysFilter(DateTime.utc(2024, 3, 1), DateTime.utc(2024, 3, 31))], SearchMode.any),
      Clause(const [TypeFilter(SearchType.screenshots)], SearchMode.none),
    ];

    await engine.days(chosen);

    final sent = host.asked.single;
    expect(
      sent.map((c) => (c.values.single.runtimeType, c.mode)),
      unorderedEquals([
        (search_api.PlaceFilterMessage, search_api.ModeMessage.any),
        (search_api.DaysFilterMessage, search_api.ModeMessage.any),
        (search_api.TypeFilterMessage, search_api.ModeMessage.none),
      ]),
    );
    final days = sent.map((c) => c.values.single).whereType<search_api.DaysFilterMessage>().single;
    expect(days.toDay - days.fromDay, 30, reason: 'both days included');
  });

  test('a chip read from the words comes back with its words, key, state and candidates', () async {
    host.answer = search_api.SearchAnswerMessage(
      chips: [
        search_api.ChipMessage(
          mode: search_api.ModeMessage.any,
          values: [
            search_api.PickMessage(
              value: search_api.PersonFilterMessage(id: 'p7'),
              label: 'June',
            ),
          ],
          start: 0,
          end: 4,
          key: 'june',
          state: search_api.ChipStateMessage.undecided,
          candidates: [
            search_api.PickMessage(
              value: search_api.PersonFilterMessage(id: 'p7'),
              label: 'June',
            ),
            search_api.PickMessage(value: search_api.MonthFilterMessage(month: search_api.MonthMessage.june)),
          ],
        ),
      ],
      items: ['a'],
      sections: [],
      cantLoad: false,
      indexingLeft: 0,
      declined: [],
    );

    final answer = await engine.search((text: 'june', chosen: const [], declined: const {}, picks: const {}));

    final chip = answer.chips.single;
    expect((chip.words, chip.key, chip.state), ((start: 0, end: 4), 'june', ChipState.undecided));
    expect(chip.candidates.map((c) => c.value), [const PersonFilter('p7'), const MonthFilter(Month.june)]);
  });

  test('a search the bridge fails on answers that Photo search can\'t load', () async {
    final answer = await engine.search((text: 'dog', chosen: const [], declined: const {}, picks: const {}));
    expect(answer.cantLoad, isTrue);
  });

  test('a suggestion the bridge fails on suggests nothing', () async {
    expect(await engine.suggest('pri'), isEmpty);
  });

  test('the enums the host maps by position are declared in the engine\'s order', () {
    const engine = '../engine/core/src/main/kotlin/in/onpy/lightview/engine';
    final query = File('$engine/browse/search/Query.kt').readAsStringSync();
    // An enum's entries after [after] in [source], without comments, singular and in lower case.
    List<String> kotlin(String source, String name, {String after = ''}) {
      final from = source.indexOf('enum class $name {', source.indexOf(after));
      final body = source.substring(from, source.indexOf('}', from)).split('{')[1];
      return [
        for (final e in body.replaceAll(RegExp(r'/\*\*[\s\S]*?\*/'), '').split(',').map((e) => e.trim()))
          if (e.isNotEmpty) _entry(e),
      ];
    }

    List<String> dart(List<Enum> values) => [for (final v in values) _entry(v.name)];

    expect(dart(search_api.ModeMessage.values), kotlin(query, 'Mode'));
    expect(dart(search_api.PhotoCollectionMessage.values), kotlin(query, 'PhotoCollection'));
    expect(dart(search_api.SeasonMessage.values), kotlin(query, 'Season'));
    expect(dart(search_api.ChipStateMessage.values), kotlin(query, 'State', after: 'class Chip('));
    expect(dart(search_api.SectionKindMessage.values), kotlin(query, 'Kind', after: 'class Section('));
    expect(dart(search_api.MediaTypeMessage.values), kotlin(query, 'MediaType'));
    final phone = File('../engine/source/src/main/kotlin/in/onpy/lightview/engine/source/PhoneSource.kt')
        .readAsStringSync();
    expect(dart(TrashMoveMessage.values), kotlin(phone, 'TrashMove'));
  });

  test('a photo opens at its preview\'s size, which the catalog may not know yet', () async {
    final item = await PigeonViewer(_Viewer()).open('p1');

    expect(item.opened, isA<OpenedPhoto>().having((p) => (p.width, p.height), 'size', (1080, 1440)));
    expect(item.details?.onPhone, isTrue);
  });

  test('a share says why each item that didn\'t go was left out', () async {
    final outcome = await PigeonViewer(_Viewer()).share({'a', 'b'}, originals: true);

    expect(outcome.notDone, [NotExported.offline]);
  });
}

/// "MotionPhoto" and "motionPhotos" alike: "motionphoto".
String _entry(String name) {
  final lower = name.toLowerCase();
  return lower.endsWith('s') ? lower.substring(0, lower.length - 1) : lower;
}
