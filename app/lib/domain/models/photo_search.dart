// SPDX-License-Identifier: GPL-3.0-or-later
import 'search_query.dart';

/// Where in a search's text some words are: [start] included, [end] excluded.
typedef WordsRange = ({int start, int end});

/// A clause in force, or left out, and how it got there.
sealed class SearchChip {
  const SearchChip(this.held);

  final PickedClause held;
}

/// Set by hand: removing it drops it.
final class ChosenChip extends SearchChip {
  const ChosenChip(super.held);
}

/// [lit]: read for sure, or picked by the owner. [guessed]: read with a typo, or stepped up from a
/// place. [undecided]: the words name several things alike and none is picked; of one kind, the
/// clause holds any of them, a person and a month the likelier.
enum ChipState { lit, guessed, undecided }

/// Read from [words] of the text searched, applied as [state] says. Removing it declines [key]: those
/// words stay words. [candidates] are everything the words name alike when they name several (two
/// Priyas), the likeliest first, to choose among; [steppedFrom] is the place typed when the library
/// has no photo of it and this is the region or country around it.
final class TypedChip extends SearchChip {
  const TypedChip(
    super.held, {
    required this.words,
    required this.key,
    this.state = ChipState.lit,
    this.candidates = const [],
    this.steppedFrom,
  });

  final WordsRange words;
  final String key;
  final ChipState state;
  final List<Pick> candidates;
  final String? steppedFrom;

  bool get undecided => state == ChipState.undecided;
}

/// A search to run. [text] is as typed; [chosen] the clauses set by hand, at most one of each kind
/// holding values and one excluding them; [declined] the keys of readings taken back; [picks] the
/// values, of one kind, chosen for words several things are called, by their key.
typedef SearchRequest = ({
  String text,
  List<Clause> chosen,
  Set<String> declined,
  Map<String, List<SearchFilter>> picks,
});

enum SectionKind { nearby, otherMatches }

/// Where a tier after the first begins in [SearchAnswer.ids]: a city's ring around it, or the words
/// searched as words after such a section.
typedef Section = ({int start, SectionKind kind});

/// [chips] are those read from the words; [ids] in their order, a snapshot that indexing doesn't
/// change; [indexingLeft] photos couldn't be compared yet. [cantLoad]: Photo search couldn't load,
/// or the search failed, and nothing else answered.
class SearchAnswer {
  const SearchAnswer(
    this.ids, {
    this.chips = const [],
    this.sections = const [],
    this.indexingLeft = 0,
    this.cantLoad = false,
    this.declined = const {},
  });

  final List<String> ids;
  final List<TypedChip> chips;
  final List<Section> sections;
  final int indexingLeft;
  final bool cantLoad;

  /// The readings taken back that the words still hold; the others are forgotten.
  final Set<String> declined;
}

/// A name the words being typed may be heading for: choosing it sets [pick] by hand and takes the
/// text from [replaceFrom] out of the field. [photos] are those it holds.
typedef SearchSuggestion = ({Pick pick, int photos, int replaceFrom});

/// Example searches for Photo search; [dog], [cake] and [snow] also describe it in Settings.
enum SearchExample { dog, cake, snow, beach, cat, bicycle, food, car, park }
