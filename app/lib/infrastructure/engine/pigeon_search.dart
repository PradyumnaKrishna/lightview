// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/services.dart';

import '../../domain/models/library_day.dart';
import '../../domain/models/photo_search.dart';
import '../../domain/models/search_query.dart';
import 'clients.dart';
import 'pigeon/search.g.dart' as pigeon;

class PigeonSearch implements SearchClient {
  PigeonSearch([pigeon.SearchApi? api]) : _search = api ?? pigeon.SearchApi();

  final pigeon.SearchApi _search;

  @override
  Future<SearchAnswer> search(SearchRequest request) async {
    final pigeon.SearchAnswerMessage m;
    try {
      m = await _search.search(
        pigeon.SearchRequestMessage(
          text: request.text,
          chosen: [for (final c in request.chosen) _clause(c)],
          declined: request.declined.toList(),
          picks: {
            for (final MapEntry(:key, :value) in request.picks.entries) key: [for (final v in value) _filter(v)],
          },
        ),
      );
    } on PlatformException {
      // The bridge failing: the host gives its own failures the same way.
      return const SearchAnswer([], cantLoad: true);
    }
    return SearchAnswer(
      m.items,
      chips: [for (final c in m.chips) _chip(c)],
      sections: [
        for (final s in m.sections)
          (
            start: s.start,
            kind: switch (s.kind) {
              pigeon.SectionKindMessage.nearby => SectionKind.nearby,
              pigeon.SectionKindMessage.otherMatches => SectionKind.otherMatches,
            },
          ),
      ],
      indexingLeft: m.indexingLeft,
      cantLoad: m.cantLoad,
      declined: m.declined.toSet(),
    );
  }

  @override
  void cancelSearch() => unawaited(_search.cancelSearch());

  @override
  Future<List<SearchSuggestion>> suggest(String text) async {
    final List<pigeon.SuggestionMessage> found;
    try {
      found = await _search.suggest(text);
    } on PlatformException {
      // Asked at every key and never awaited by the field: a failure just suggests nothing.
      return const [];
    }
    return [
      for (final s in found)
        (pick: (value: _fromFilter(s.filter), label: s.label), photos: s.photos, replaceFrom: s.replaceFrom),
    ];
  }

  @override
  void prepareSearch() => unawaited(_search.prepareSearch());

  @override
  Future<List<PickCount>> places() async => [
    for (final p in await _search.places()) (pick: (value: PlaceFilter(p.id), label: p.name), count: p.count),
  ];

  @override
  Future<List<CameraCount>> cameras() async => [
    for (final c in await _search.cameras()) (name: c.name, count: c.count, maker: c.maker, model: c.model),
  ];

  @override
  Future<List<({int year, String itemId})>> years() async => [
    for (final y in await _search.years()) (year: y.year, itemId: y.itemId),
  ];

  @override
  Future<List<LibraryDay>> days(List<Clause> chosen) async => [
    for (final d in await _search.days([for (final c in chosen) _clause(c)]))
      (day: _day(d.epochDay), count: d.count, signature: d.signature),
  ];

  @override
  Future<List<String>> between(List<Clause> chosen, DateTime from, DateTime until) =>
      _search.between([for (final c in chosen) _clause(c)], _epochDay(from), _epochDay(until));

  static TypedChip _chip(pigeon.ChipMessage c) => TypedChip(
    PickedClause([for (final p in c.values) _pick(p)], SearchMode.values.byName(c.mode.name)),
    words: (start: c.start, end: c.end),
    key: c.key,
    state: switch (c.state) {
      pigeon.ChipStateMessage.lit => ChipState.lit,
      pigeon.ChipStateMessage.guessed => ChipState.guessed,
      pigeon.ChipStateMessage.undecided => ChipState.undecided,
    },
    candidates: [for (final p in c.candidates) _pick(p)],
    steppedFrom: c.steppedFrom,
  );

  static Pick _pick(pigeon.PickMessage p) => (value: _fromFilter(p.value), label: p.label);

  static pigeon.ClauseMessage _clause(Clause c) => pigeon.ClauseMessage(
    mode: pigeon.ModeMessage.values.byName(c.mode.name),
    values: [for (final v in c.values) _filter(v)],
  );

  static pigeon.FilterMessage _filter(SearchFilter f) => switch (f) {
    PersonFilter(:final id) => pigeon.PersonFilterMessage(id: id),
    PlaceFilter(:final id) => pigeon.PlaceFilterMessage(id: id),
    DaysFilter(:final from, :final to) => pigeon.DaysFilterMessage(fromDay: _epochDay(from), toDay: _epochDay(to)),
    SeasonFilter(:final season, :final year) => pigeon.SeasonFilterMessage(
      season: pigeon.SeasonMessage.values.byName(season.name),
      year: year,
    ),
    MonthFilter(:final month, :final year) => pigeon.MonthFilterMessage(
      month: pigeon.MonthMessage.values.byName(month.name),
      year: year,
    ),
    CameraFilter(:final name) => pigeon.CameraFilterMessage(name: name),
    TypeFilter(:final type) => pigeon.TypeFilterMessage(type: pigeon.MediaTypeMessage.values.byName(type.name)),
    CollectionFilter(:final collection) => pigeon.CollectionFilterMessage(
      collection: pigeon.PhotoCollectionMessage.values.byName(collection.name),
    ),
  };

  static SearchFilter _fromFilter(pigeon.FilterMessage f) => switch (f) {
    pigeon.PersonFilterMessage(:final id) => PersonFilter(id),
    pigeon.PlaceFilterMessage(:final id) => PlaceFilter(id),
    pigeon.DaysFilterMessage(:final fromDay, :final toDay) => DaysFilter(_day(fromDay), _day(toDay)),
    pigeon.SeasonFilterMessage(:final season, :final year) => SeasonFilter(
      Season.values.byName(season.name),
      year: year,
    ),
    pigeon.MonthFilterMessage(:final month, :final year) => MonthFilter(Month.values.byName(month.name), year: year),
    pigeon.CameraFilterMessage(:final name) => CameraFilter(name),
    pigeon.TypeFilterMessage(:final type) => TypeFilter(SearchType.values.byName(type.name)),
    pigeon.CollectionFilterMessage(:final collection) => CollectionFilter(
      SearchCollection.values.byName(collection.name),
    ),
  };

  /// Days travel as epoch days of wall-clock dates held in UTC fields.
  static int _epochDay(DateTime day) =>
      DateTime.utc(day.year, day.month, day.day).millisecondsSinceEpoch ~/ Duration.millisecondsPerDay;

  static DateTime _day(int epochDay) =>
      DateTime.fromMillisecondsSinceEpoch(epochDay * Duration.millisecondsPerDay, isUtc: true);
}
