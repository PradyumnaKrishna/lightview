// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math';

import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../domain/models/photo_search.dart';
import '../domain/models/scope.dart';
import '../domain/models/search_query.dart';
import '../domain/models/smart_features.dart';
import 'engine_providers.dart';
import 'smart_features_providers.dart';

/// Whether words also match what is in a photo; null until the features are known.
final photoSearchReadyProvider = Provider.autoDispose<bool?>(
  (ref) => ref.watch(
    smartFeaturesProvider.select(
      (features) => switch (features.value?.where((f) => f.feature == Feature.photoSearch).firstOrNull) {
        null => null,
        final f => f.state is FeatureOn && f.missingBytes == 0,
      },
    ),
  ),
);

sealed class SearchResults {
  const SearchResults();
}

/// Nothing searched: examples and quick links.
final class SearchStart extends SearchResults {
  const SearchStart();
}

/// By date, as the library's search finds them by name.
final class SearchByName extends SearchResults {
  const SearchByName(this.scope);
  final Scope scope;
}

/// In Photo search's order.
final class SearchRanked extends SearchResults {
  const SearchRanked(this.scope, this.indexingLeft);
  final Scope scope;
  final int indexingLeft;
}

/// Photo search was ready, but this search failed: its text tower wouldn't open, or the host failed.
final class SearchCantLoad extends SearchResults {
  const SearchCantLoad();
}

/// [query] is the one [results] are for, null at the start. While [searching], the last results stay.
typedef SearchState = ({List<SearchExample> examples, SearchQuery? query, SearchResults results, bool searching});

/// The Search screen's: three examples drawn when it opens, kept until it closes.
final searchProvider = NotifierProvider.autoDispose<Search, SearchState>(Search.new);

class Search extends Notifier<SearchState> {
  /// Counts searches: only the latest one's answer is shown.
  var _runs = 0;

  @override
  SearchState build() {
    final library = ref.read(libraryClientProvider)..prepareSearch();
    ref.listen(photoSearchReadyProvider, (before, now) {
      if (now == true && before != true) library.prepareSearch();
    });
    return (
      examples: (List.of(SearchExample.values)..shuffle(Random())).take(3).toList(),
      query: null,
      results: const SearchStart(),
      searching: false,
    );
  }

  /// Runs [query], or goes back to the start when it is empty, unless [all] asks for every item.
  /// Words go to Photo search while it is ready, else to the library's search by name.
  Future<void> run(SearchQuery query, {bool all = false}) async {
    final run = ++_runs;
    if (query.isEmpty && !all) {
      state = (examples: state.examples, query: null, results: const SearchStart(), searching: false);
      return;
    }
    if (query.words.isEmpty || ref.read(photoSearchReadyProvider) != true) {
      state = (examples: state.examples, query: query, results: SearchByName(searchScope(query)), searching: false);
      return;
    }
    state = (examples: state.examples, query: query, results: state.results, searching: true);
    PhotoSearchOutcome outcome;
    try {
      outcome = await ref.read(libraryClientProvider).photoSearch(query);
    } on Exception {
      // The bridge failing: the host gives its own failures as can't load.
      outcome = const PhotoSearchNotAvailable(PhotoSearchUnavailable.cantLoad);
    } finally {
      if (ref.mounted && run == _runs && state.searching) {
        state = (examples: state.examples, query: query, results: state.results, searching: false);
      }
    }
    if (!ref.mounted || run != _runs) return;
    state = (
      examples: state.examples,
      query: query,
      results: switch (outcome) {
        PhotoSearchResults(:final ids, :final indexingLeft) => SearchRanked(
          ref.read(rankedListProvider.notifier).keep(ids),
          indexingLeft,
        ),
        PhotoSearchNotAvailable(why: PhotoSearchUnavailable.cantLoad) => const SearchCantLoad(),
        PhotoSearchNotAvailable() => SearchByName(searchScope(query)),
      },
      searching: false,
    );
  }
}
