// SPDX-License-Identifier: GPL-3.0-or-later
part of 'fake_engine.dart';

/// Search over the fake library, with its readings scripted by tests.
class FakeSearch implements SearchClient {
  FakeSearch(this._engine, {this.photoSearchTime = Duration.zero});

  final FakeEngine _engine;

  /// How long a Photo search takes, as the text tower opening would.
  Duration photoSearchTime;

  /// The next Photo search fails to open the text tower, which leaves the feature unable to load.
  bool failPhotoSearchNext = false;

  /// What [search] reads in a search's text, by the text trimmed and in lower case; text not here is
  /// all words. Tests add their own; a few are canned for `--dart-define=ENGINE=fake`.
  final Map<String, List<FakeReading>> readings = {
    'panaji': [
      const FakeReading('panaji', [PlaceFilter('Panaji')], labels: ['Panaji']),
    ],
    'bengaluru': [
      const FakeReading('bengaluru', [PlaceFilter('Bengaluru')], labels: ['Bengaluru']),
    ],
    'videos': [
      const FakeReading('videos', [TypeFilter(SearchType.videos)]),
    ],
  };

  /// Answers from [readings], scripted by tests: their clauses and the hand-set ones hold, the words
  /// left match names and, while Photo search is ready, a few photos by meaning.
  @override
  Future<SearchAnswer> search(SearchRequest request) async {
    await Future<void>.delayed(photoSearchTime);
    if (failPhotoSearchNext) {
      failPhotoSearchNext = false;
      _engine.smartFeatures.set(Feature.photoSearch, const FeatureCantLoad());
      return const SearchAnswer([], cantLoad: true);
    }
    final text = request.text.toLowerCase();
    final read = [
      for (final r in readings[text.trim()] ?? const <FakeReading>[])
        if (text.indexOf(r.words) case final start when start >= 0 && !request.declined.contains(r.words))
          r.chip(start, request.picks[r.words]),
    ];
    final clauses = [...request.chosen, for (final c in read) c.held.clause];
    final left = read.fold(text, (t, c) => t.replaceFirst(c.key, ' ')).split(' ').where((w) => w.isNotEmpty).join(' ');
    final items = _engine._found(collectionsOf(clauses));
    final named = _matcher(clauses, left);
    final filtered = _matcher(clauses);
    final ring = switch (clauses.where((c) => c.kind == SearchKind.place && c.mode != SearchMode.none).firstOrNull) {
      Clause(values: [PlaceFilter(:final id)]) when _nearby[id] != null => _matcher([
        for (final c in clauses)
          if (c.kind != SearchKind.place) c,
        Clause.of(PlaceFilter(_nearby[id]!)),
      ], left),
      _ => null,
    };
    final meaning = _engine.smartFeatures.photoSearchReady ? left : '';
    final scored = <(String, int)>[
      if (meaning.isNotEmpty)
        for (final f in items)
          if (filtered(f) && !named(f))
            if (Object.hash(meaning, f.item.id) % 100 case final score when score < 8) (f.item.id, score),
    ]..sort((a, b) => b.$2.compareTo(a.$2));
    final first = [
      for (final f in items)
        if (named(f)) f.item.id,
      for (final (id, _) in scored) id,
    ];
    final nearby = [
      if (ring != null)
        for (final f in items)
          if (ring(f)) f.item.id,
    ];
    return SearchAnswer(
      [...first, ...nearby],
      chips: read,
      sections: [if (nearby.isNotEmpty) (start: first.length, kind: SectionKind.nearby)],

      declined: request.declined,
    );
  }

  /// People and places whose names start with the last word typed, as the engine's do.
  @override
  Future<List<SearchSuggestion>> suggest(String text) async {
    final match = RegExp(r'(\S+)$').firstMatch(text);
    if (match == null || match.group(1)!.length < 2) return const [];
    final typed = match.group(1)!.toLowerCase();
    return [
      for (final p in _engine.people.now)
        if (p.name case final name? when name.toLowerCase().startsWith(typed))
          (pick: (value: PersonFilter(p.id), label: name), photos: p.photos, replaceFrom: match.start),
      for (final place in FakeEngine._places)
        if (place.toLowerCase().startsWith(typed))
          (
            pick: (value: PlaceFilter(place), label: place),
            photos: _engine._items.where((f) => f.place == place).length,
            replaceFrom: match.start,
          ),
    ];
  }

  /// A town in a city's ring around it, as the engine's areas would have it.
  static const _nearby = {'Bengaluru': 'Mysuru'};

  @override
  void cancelSearch() {}

  @override
  void prepareSearch() {}

  @override
  Future<List<PickCount>> places() async => [
    for (final (name, count) in _counts((f) => f.place).take(200))
      (pick: (value: PlaceFilter(name), label: name), count: count),
  ];

  @override
  Future<List<CameraCount>> cameras() async => [
    for (final (name, count) in _counts((f) => f.camera))
      (name: name, count: count, maker: makers[name], model: name.split(' ').skip(1).join(' ')),
  ];

  /// Each camera's maker, its name's first word unless a test takes it away.
  final Map<String, String> makers = {for (final name in FakeEngine._cameras) name: name.split(' ').first};

  @override
  Future<List<({int year, String itemId})>> years() async {
    final newest = <int, String>{};
    for (final f in _engine._items.where((f) => f.shown)) {
      newest.putIfAbsent(f.item.capturedAt.year, () => f.item.id);
    }
    return [for (final MapEntry(:key, :value) in newest.entries) (year: key, itemId: value)];
  }

  List<(String, int)> _counts(String Function(_Fake) of) {
    final counts = <String, int>{};
    for (final f in _engine._items.where((f) => f.shown)) {
      counts[of(f)] = (counts[of(f)] ?? 0) + 1;
    }
    return [for (final e in counts.entries) (e.key, e.value)]..sort((a, b) => b.$2.compareTo(a.$2));
  }

  @override
  Future<List<LibraryDay>> days(List<Clause> chosen) async =>
      _engine._count(_engine._found(collectionsOf(chosen)).where(_matcher(chosen)));

  @override
  Future<List<String>> between(List<Clause> chosen, DateTime from, DateTime until) async {
    final held = _matcher(chosen);
    return [
      for (final f in _engine._found(collectionsOf(chosen)))
        if (!FakeEngine._dayOf(f.item).isBefore(from) && FakeEngine._dayOf(f.item).isBefore(until) && held(f))
          f.item.id,
    ];
  }

  /// The engine's search rules: every clause, and every word starting a word of the name, folder,
  /// camera or place names.
  bool Function(_Fake) _matcher(List<Clause> clauses, [String words = '']) {
    final separators = RegExp(r'[\s/_\-.,]+');
    final terms = words.toLowerCase().split(separators).where((w) => w.isNotEmpty).toList();
    bool holds(_Fake f, SearchFilter value) {
      final day = FakeEngine._dayOf(f.item);
      return switch (value) {
        PersonFilter(:final id) => _engine.people.holds(id, f.item.id),
        PlaceFilter(:final id) => f.place == id,
        CameraFilter(:final name) => f.camera == name,
        TypeFilter(:final type) => f.types.contains(type),
        CollectionFilter(:final collection) => switch (collection) {
          SearchCollection.favorites => f.item.isFavorite && !f.archived,
          SearchCollection.archive => f.archived,
          SearchCollection.trash => f.item.trashedUntil != null,
        },
        DaysFilter(:final from, :final to) => !day.isBefore(from) && !day.isAfter(to),
        MonthFilter(:final month, :final year) => day.month == month.index + 1 && (year == null || day.year == year),
        // The fake has no seasons: nothing tests one.
        SeasonFilter() => false,
      };
    }

    return (f) {
      for (final c in clauses) {
        final held = switch (c.mode) {
          SearchMode.all => c.values.every((v) => holds(f, v)),
          SearchMode.any => c.values.any((v) => holds(f, v)),
          SearchMode.none => !c.values.any((v) => holds(f, v)),
        };
        if (!held) return false;
      }
      if (terms.isEmpty) return true;
      final text = ' ${[f.name, f.folder, f.camera, f.place].join(' ').toLowerCase().replaceAll(separators, ' ')}';
      return terms.every((t) => text.contains(' $t'));
    };
  }
}

/// Some words of a search's text, in lower case, and what [FakeSearch.search] reads in them: [values]
/// any of them, called [labels] (none for dates and types). With [candidates], the words name
/// several things alike: undecided until the owner picks among them.
class FakeReading {
  const FakeReading(
    this.words,
    this.values, {
    this.labels = const [],
    this.candidates = const [],
    this.guessed = false,
    this.mode = SearchMode.any,
  });

  final String words;
  final List<SearchFilter> values;
  final List<String> labels;
  final List<Pick> candidates;

  /// Read with a typo or stepped up: outlined until the owner keeps it ([picked]).
  final bool guessed;

  final SearchMode mode;

  /// Its chip with its words at [start], read as the candidates [picked] when they are some.
  TypedChip chip(int start, List<SearchFilter>? picked) {
    final range = (start: start, end: start + words.length);
    final chosen = [
      for (final c in candidates)
        if (picked?.contains(c.value) ?? false) c,
    ];
    if (chosen.isNotEmpty) {
      return TypedChip(PickedClause(chosen, SearchMode.any), words: range, key: words, candidates: candidates);
    }
    return TypedChip(
      PickedClause([
        for (var i = 0; i < values.length; i++) (value: values[i], label: labels.isEmpty ? null : labels[i]),
      ], mode),
      words: range,
      key: words,
      state: candidates.isNotEmpty
          ? ChipState.undecided
          : guessed && picked == null
          ? ChipState.guessed
          : ChipState.lit,
      candidates: candidates,
    );
  }
}
