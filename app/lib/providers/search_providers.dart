// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math';

import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../domain/models/media_item.dart';
import '../domain/models/photo_search.dart';
import '../domain/models/scope.dart';
import '../domain/models/search_query.dart';
import '../domain/models/smart_features.dart';
import 'engine_providers.dart';
import 'folders_providers.dart';
import 'people_providers.dart';
import 'smart_features_providers.dart';

final photoSearchFeatureProvider = Provider.autoDispose<SmartFeature?>(
  (ref) => ref.watch(
    smartFeaturesProvider.select((all) => all.value?.where((f) => f.feature == Feature.photoSearch).firstOrNull),
  ),
);

/// Whether words also match what is in a photo.
final photoSearchReadyProvider = Provider.autoDispose<bool>(
  (ref) => switch (ref.watch(photoSearchFeatureProvider)) {
    final f? => f.state is FeatureOn && f.missingBytes == 0 && f.firstPassDone,
    null => false,
  },
);

/// The kinds the library has something of: people, places and cameras come and go, and a kind still being read counts
/// as there, as it mostly is.
final searchKindsProvider = Provider.autoDispose<List<SearchKind>>((ref) {
  bool any(FutureProvider<List<Object?>> facets) => ref.watch(facets.select((f) => f.value?.isNotEmpty ?? true));
  final has = {
    SearchKind.person: ref.watch(peopleOnProvider) == true && ref.watch(visiblePeopleProvider)?.isNotEmpty == true,
    SearchKind.place: any(placesProvider),
    SearchKind.camera: any(camerasProvider),
  };
  return [
    for (final kind in SearchKind.values)
      if (has[kind] ?? true) kind,
  ];
});

/// The collections a search can look in, those the library has: the archive is for Drive's photos, the trash for the
/// phone's.
final searchCollectionsProvider = Provider.autoDispose<List<SearchCollection>>((ref) {
  final (:archive, :trash) = ref.watch(removalsProvider);
  return [SearchCollection.favorites, if (archive) SearchCollection.archive, if (trash) SearchCollection.trash];
});

/// The newest years with photos, each with the photo that stands for it: the ones the Date picker shows. A range reaches
/// the others.
final recentYearsProvider = FutureProvider.autoDispose<List<({int year, MediaItem? cover})>>((ref) async {
  final years = (await ref.watch(yearsProvider.future)).take(5).toList();
  final items = await ref.watch(libraryClientProvider).itemsOf([for (final y in years) y.itemId]);
  final byId = {for (final i in items) i.id: i};
  return [for (final (:year, :itemId) in years) (year: year, cover: byId[itemId])];
});

/// A maker's cameras, the most used first; [name] is null for those whose photos name no maker. [names] are the values
/// that find a camera: more than one when its photos write its maker in two ways.
typedef CameraMaker = ({String? name, List<({String model, List<String> names})> cameras});

/// The makers of the library's cameras, the most used first, and last the cameras that name none.
final cameraMakersProvider = FutureProvider.autoDispose<List<CameraMaker>>((ref) async {
  final photos = <String?, int>{};
  final models = <String?, Map<String, List<String>>>{};
  for (final c in await ref.watch(camerasProvider.future)) {
    photos[c.maker] = (photos[c.maker] ?? 0) + c.count;
    models.putIfAbsent(c.maker, () => {}).putIfAbsent(c.model, () => []).add(c.name);
  }
  final makers = [...models.keys]..sort((a, b) => a == null ? 1 : (b == null ? -1 : photos[b]!.compareTo(photos[a]!)));
  return [
    for (final maker in makers)
      (
        name: maker,
        cameras: [
          for (final MapEntry(key: model, value: names) in models[maker]!.entries) (model: model, names: names),
        ],
      ),
  ];
});

/// What the owner is asking: the words as typed, the clauses set by hand, named as the picker that
/// set them named them, the readings taken back and what was picked among the things some words
/// name alike.
class SearchDraft {
  const SearchDraft({this.text = '', this.chosen = const [], this.declined = const {}, this.picks = const {}});

  final String text;
  final List<PickedClause> chosen;
  final Set<String> declined;
  final Map<String, List<SearchFilter>> picks;

  SearchDraft copyWith({
    String? text,
    List<PickedClause>? chosen,
    Set<String>? declined,
    Map<String, List<SearchFilter>>? picks,
  }) => SearchDraft(
    text: text ?? this.text,
    chosen: chosen ?? this.chosen,
    declined: declined ?? this.declined,
    picks: picks ?? this.picks,
  );
}

sealed class SearchView {
  const SearchView();
}

/// Nothing searched: who and what there is to search for.
final class SearchStart extends SearchView {
  const SearchStart();
}

/// Clauses without words: by date, with the timeline's headers.
final class SearchByDate extends SearchView {
  const SearchByDate(this.scope);
  final Scope scope;
}

/// Words: in the engine's order, tier by tier, as [read]'s answer to its text gave them.
final class SearchRanked extends SearchView {
  const SearchRanked(this.scope, this.read);
  final Scope scope;
  final ({String text, SearchAnswer answer}) read;
}

/// Photo search was ready, but the search of [text] failed: its text tower wouldn't open, or the
/// host failed.
final class SearchCantLoad extends SearchView {
  const SearchCantLoad(this.text);
  final String text;
}

/// The names typing [forText] may be heading for, kept until the next key's arrive.
typedef Suggestions = ({String forText, List<SearchSuggestion> names});

/// The Search screen: the [draft] being asked and the [view] of the last search run, kept while the
/// next is [searching].
class SearchState {
  SearchState({
    required this.examples,
    this.draft = const SearchDraft(),
    this.view = const SearchStart(),
    this.searching = false,
    this.suggestions = (forText: '', names: const []),
  });

  final List<SearchExample> examples;
  final SearchDraft draft;
  final SearchView view;
  final bool searching;
  final Suggestions suggestions;

  SearchState copyWith({SearchDraft? draft, SearchView? view, bool? searching, Suggestions? suggestions}) =>
      SearchState(
        examples: examples,
        draft: draft ?? this.draft,
        view: view ?? this.view,
        searching: searching ?? this.searching,
        suggestions: suggestions ?? this.suggestions,
      );

  /// The text the answer shown read, whose chips pair with it; null when no answer is shown.
  String? get searched => switch (view) {
    SearchRanked(:final read) => read.text,
    SearchCantLoad(:final text) => text,
    SearchStart() || SearchByDate() => null,
  };

  /// The chips to show: each value set by hand, but the people, the collections and the cameras, which share one chip
  /// each; then what the shown answer read from words the field still holds, less the readings taken back since and
  /// those of a kind now set by hand, which the words no longer set; people add up.
  late final List<SearchChip> chips = _chips();

  List<SearchChip> _chips() {
    final byHand = {
      for (final c in draft.chosen)
        if (c.mode != SearchMode.none && c.kind != SearchKind.person) c.kind,
    };
    final read = searched ?? '';
    final readChips = switch (view) {
      SearchRanked(:final read) => read.answer.chips,
      _ => const <TypedChip>[],
    };
    return [
      for (final c in draft.chosen)
        if (_shared.contains(c.kind) && c.mode != SearchMode.none)
          ChosenChip(c)
        else
          for (final p in c.picks) ChosenChip(PickedClause([p], c.mode)),
      for (final c in readChips)
        if (holdsWords(draft.text, read, c.words) &&
            !draft.declined.contains(c.key) &&
            !(c.held.mode != SearchMode.none && byHand.contains(c.held.kind)))
          c,
    ];
  }

  /// The values of [kind] the search holds photos to now, by hand or from the words; not those of
  /// words still undecided between several, which no one chose.
  List<Pick> inForce(SearchKind kind) => [
    for (final c in chips)
      if (c.held.kind == kind && c.held.mode != SearchMode.none && !_undecided(c)) ...c.held.picks,
  ];

  /// How [inForce]'s values of [kind] hold together: as their one chip does, else the kind's own way,
  /// as separate chips hold together.
  SearchMode modeOf(SearchKind kind) => switch ([
    for (final c in chips)
      if (c.held.kind == kind && c.held.mode != SearchMode.none && !_undecided(c)) c.held.mode,
  ]) {
    [final mode] => mode,
    _ => Clause.handMode(kind),
  };
}

const _shared = {SearchKind.person, SearchKind.collection, SearchKind.camera};

bool _undecided(SearchChip c) => c is TypedChip && c.undecided;

/// One pick per value, the last one's name.
List<Pick> _distinct(List<Pick> picks) => {for (final p in picks) p.value: p}.values.toList();

/// Whether [text] still holds the words [read] held at [r], as whole words.
bool holdsWords(String text, String read, WordsRange r) {
  if (r.end > text.length || r.end > read.length || text.substring(r.start, r.end) != read.substring(r.start, r.end)) {
    return false;
  }
  bool wordAt(int i) => i >= 0 && i < text.length && _wordChar.hasMatch(text[i]);
  return !wordAt(r.start - 1) && !wordAt(r.end);
}

final _wordChar = RegExp(r'[\p{L}\p{M}\p{N}]', unicode: true);

/// The Search screen's: three examples drawn when it opens, kept until it closes. A search opened
/// on a starting filter has its own, in a scope of its own.
final searchProvider = NotifierProvider.autoDispose<SearchController, SearchState>(SearchController.new);

/// Every command changes the draft in one place, and those that change the search run it as a new
/// request: an answer to an older one is dropped.
class SearchController extends Notifier<SearchState> {
  var _requests = 0;
  var _suggests = 0;

  @override
  SearchState build() {
    final search = ref.read(searchClientProvider)..prepareSearch();
    ref.onDispose(search.cancelSearch);
    ref.listen(photoSearchReadyProvider, (before, now) {
      if (now) search.prepareSearch();
    });
    return SearchState(examples: (List.of(SearchExample.values)..shuffle(Random())).take(3).toList());
  }

  /// The words as typed now; names they may be heading for follow. Searches only on [submit].
  void type(String text) {
    if (text == state.draft.text) return;
    state = state.copyWith(draft: state.draft.copyWith(text: text));
    _suggest(text);
  }

  Future<void> submit() => _run();

  /// Sets [kind]'s clause by hand to [values] held in [mode] (the kind's own by default), or clears
  /// it for none; a clause leaving values of [kind] out stays. Words read as what is set leave the
  /// field: left, they would be searched as words too. Words still undecided stay so.
  Future<void> choose(SearchKind kind, List<Pick> values, {SearchMode? mode}) {
    final draft = state.draft;
    final text = _cut(draft.text, [
      for (final c in state.chips)
        if (c is TypedChip && !c.undecided && c.held.kind == kind && c.held.mode != SearchMode.none) c.words,
    ]);
    state = state.copyWith(
      draft: draft.copyWith(
        text: text,
        chosen: [
          for (final c in draft.chosen)
            if (c.kind != kind || c.mode == SearchMode.none) c,
          if (values.isNotEmpty) PickedClause(_distinct(values), mode ?? Clause.handMode(kind)),
        ],
      ),
    );
    return _run();
  }

  /// Takes back every value of [kind] in force: those set by hand go, and those read from the words
  /// are declined, their words searched as words.
  Future<void> clear(SearchKind kind) => _remove([
    for (final c in state.chips)
      if (c.held.kind == kind && c.held.mode != SearchMode.none) c,
  ]);

  /// Sets [pick] by hand: people and types add to those in force, other kinds replace theirs.
  Future<void> add(Pick pick) {
    final kind = pick.value.kind;
    final adds = kind == SearchKind.person || kind == SearchKind.type;
    return choose(kind, [if (adds) ...state.inForce(kind), pick], mode: adds ? state.modeOf(kind) : null);
  }

  /// [add]s [s]'s value, and takes the words it completes out of the field while the field still
  /// begins with the text before them.
  Future<void> pick(SearchSuggestion s) {
    final typed = state.suggestions.forText;
    final kept = typed.substring(0, min(s.replaceFrom, typed.length));
    _suggests++;
    state = state.copyWith(
      draft: state.draft.text.startsWith(kept) ? state.draft.copyWith(text: kept.trimRight()) : null,
      suggestions: (forText: '', names: const []),
    );
    return add(s.pick);
  }

  /// Takes [chip]'s guess (a typo's reading, a place stepped up) as meant: its words read the same
  /// way, lit, in later searches of them while Search is open.
  Future<void> confirm(TypedChip chip) {
    final draft = state.draft;
    state = state.copyWith(draft: draft.copyWith(picks: {...draft.picks, chip.key: chip.held.clause.values}));
    return _run();
  }

  /// Reads [chip]'s words as [chosen]'s among its candidates, now and in later searches of them
  /// while Search is open, though they were taken back before; none of them declines the words.
  /// When [chosen] holds others too, or its candidates all together ([mode]), the words can't say
  /// it: they leave the field, and everyone chosen is set by hand with those set already.
  Future<void> decide(TypedChip chip, List<Pick> chosen, {SearchMode mode = SearchMode.any}) {
    final among = {for (final c in chip.candidates) c.value};
    final picked = [
      for (final p in chosen)
        if (among.contains(p.value)) p.value,
    ];
    final draft = state.draft;
    state = state.copyWith(
      draft: draft.copyWith(
        declined: picked.isEmpty ? {...draft.declined, chip.key} : ({...draft.declined}..remove(chip.key)),
        picks: picked.isEmpty ? ({...draft.picks}..remove(chip.key)) : {...draft.picks, chip.key: picked},
      ),
    );
    if (picked.length == chosen.length && (picked.length < 2 || mode == SearchMode.any)) return _run();
    final kind = chip.held.kind;
    final hand = draft.chosen.where((c) => c.kind == kind && c.mode != SearchMode.none).firstOrNull;
    state = state.copyWith(draft: state.draft.copyWith(text: _cut(draft.text, [chip.words])));
    return choose(kind, [...?hand?.picks, ...chosen], mode: mode);
  }

  /// A chip set by hand goes; one read from the words is declined, its words searched as words.
  Future<void> remove(SearchChip chip) => _remove([chip]);

  /// Clears the words, keeping the clauses set by hand.
  Future<void> clearWords() {
    state = state.copyWith(
      draft: state.draft.copyWith(text: ''),
      suggestions: (forText: '', names: const []),
    );
    return _run();
  }

  Future<void> _remove(List<SearchChip> chips) {
    final draft = state.draft;
    final dropped = {
      for (final c in chips)
        if (c is ChosenChip)
          for (final p in c.held.picks) p.value,
    };
    state = state.copyWith(
      draft: draft.copyWith(
        chosen: [
          for (final c in draft.chosen)
            if (c.picks.where((p) => !dropped.contains(p.value)).toList() case final left when left.isNotEmpty)
              PickedClause(left, c.mode),
        ],
        declined: {
          ...draft.declined,
          for (final c in chips)
            if (c is TypedChip) c.key,
        },
      ),
    );
    return _run();
  }

  /// [text] without the [ranges] of the shown answer's text that it still holds as they were.
  String _cut(String text, List<WordsRange> ranges) {
    final read = state.searched;
    if (read == null) return text;
    var cut = text;
    for (final r in [...ranges]..sort((a, b) => b.start.compareTo(a.start))) {
      if (!holdsWords(cut, read, r)) continue;
      cut = '${cut.substring(0, r.start).trimRight()} ${cut.substring(r.end).trimLeft()}'.trim();
    }
    return cut;
  }

  Future<void> _suggest(String text) async {
    final asked = ++_suggests;
    if (text.trim().isEmpty) {
      state = state.copyWith(suggestions: (forText: text, names: const []));
      return;
    }
    final names = await ref.read(searchClientProvider).suggest(text);
    if (!ref.mounted || asked != _suggests) return;
    state = state.copyWith(suggestions: (forText: text, names: names));
  }

  /// Runs the draft: no words and no clauses goes back to the start; clauses alone show by date, but for a city's
  /// photos with those near it after them; words go to the engine's search, which reads clauses from them.
  Future<void> _run() async {
    final id = ++_requests;
    final draft = state.draft;
    final words = draft.text.trim().isNotEmpty;
    void byDate() => state = state.copyWith(
      view: draft.chosen.isEmpty
          ? const SearchStart()
          : SearchByDate(
              ref.read(searchedClausesProvider.notifier).keep(ref, [for (final c in draft.chosen) c.clause]),
            ),
      searching: false,
    );
    if (!words && !draft.chosen.any((c) => c.kind == SearchKind.place && c.mode != SearchMode.none)) {
      if (state.searching) ref.read(searchClientProvider).cancelSearch();
      byDate();
      return;
    }
    state = state.copyWith(searching: true);
    final answer = await ref.read(searchClientProvider).search((
      text: draft.text,
      chosen: [for (final c in draft.chosen) c.clause],
      declined: draft.declined,
      picks: draft.picks,
    ));
    if (!ref.mounted || id != _requests) return;
    if (!words && answer.sections.isEmpty) {
      byDate();
      return;
    }
    state = state.copyWith(
      draft: state.draft.copyWith(
        // A failed answer knows nothing of the readings taken back: keep them.
        declined: answer.cantLoad ? null : answer.declined,
      ),
      view: answer.cantLoad
          ? SearchCantLoad(draft.text)
          : SearchRanked(
              ref
                  .read(rankedListProvider.notifier)
                  .keep(
                    ref,
                    answer.ids,
                    sections: answer.sections,
                    within: collectionsOf([for (final c in draft.chosen) c.clause]),
                  ),
              (text: draft.text, answer: answer),
            ),
      searching: false,
    );
  }
}
