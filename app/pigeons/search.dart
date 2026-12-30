// SPDX-License-Identifier: GPL-3.0-or-later
//
// Regenerate: dart run pigeon --input pigeons/search.dart
import 'package:pigeon/pigeon.dart';

@ConfigurePigeon(
  PigeonOptions(
    dartOut: 'lib/infrastructure/engine/pigeon/search.g.dart',
    kotlinOut: 'android/app/src/main/kotlin/in/onpy/lightview/host/search/Search.g.kt',
    kotlinOptions: KotlinOptions(package: '`in`.onpy.lightview.host.search'),
    copyrightHeader: 'pigeons/copyright.txt',
  ),
)
enum MediaTypeMessage { photos, videos, motionPhotos, livePhotos, raw, screenshots, panoramas }

/// In the engine's order: the host maps a collection by its position.
enum PhotoCollectionMessage { favorites, archive, trash }

/// [all]: every value holds (people together); [any]: one of them; [none]: none of them.
enum ModeMessage { all, any, none }

enum SeasonMessage { spring, summer, monsoon, autumn, winter }

/// In the calendar's order: the host maps a month by its position.
enum MonthMessage { january, february, march, april, may, june, july, august, september, october, november, december }

/// A value a search can hold photos to, by ID; what it is called travels beside it.
sealed class FilterMessage {}

class PersonFilterMessage extends FilterMessage {
  PersonFilterMessage({required this.id});
  String id;
}

/// A place's catalog ID, from [SearchApi.places]: a country, region, district, city or locality.
class PlaceFilterMessage extends FilterMessage {
  PlaceFilterMessage({required this.id});
  String id;
}

/// Wall-clock dates as epoch days, both included.
class DaysFilterMessage extends FilterMessage {
  DaysFilterMessage({required this.fromDay, required this.toDay});
  int fromDay;
  int toDay;
}

/// A season each year, as it falls where a photo was taken; [year] narrows it to one, a season that
/// spans New Year belonging to the year it starts in.
class SeasonFilterMessage extends FilterMessage {
  SeasonFilterMessage({required this.season});
  SeasonMessage season;
  int? year;
}

/// A month each year, or of [year].
class MonthFilterMessage extends FilterMessage {
  MonthFilterMessage({required this.month});
  MonthMessage month;
  int? year;
}

/// By its make and model, as [SearchApi.cameras] names it.
class CameraFilterMessage extends FilterMessage {
  CameraFilterMessage({required this.name});
  String name;
}

class TypeFilterMessage extends FilterMessage {
  TypeFilterMessage({required this.type});
  MediaTypeMessage type;
}

class CollectionFilterMessage extends FilterMessage {
  CollectionFilterMessage({required this.collection});
  PhotoCollectionMessage collection;
}

/// Values of one kind, combined by [mode]. Clauses hold together.
class ClauseMessage {
  ClauseMessage({required this.mode, required this.values});
  ModeMessage mode;
  List<FilterMessage> values;
}

/// A value with the name it is shown by, a person's full name, qualified when two share a name
/// ("Paris · Texas"); null for dates, types and collections, which the app words itself, and a person
/// without a name.
class PickMessage {
  PickMessage({required this.value});
  FilterMessage value;
  String? label;
}

/// [guessed]: read with a typo, or stepped up from a place. [undecided]: the words name several
/// things alike and none is picked; of one kind, the clause holds any of them, a person and a month
/// the likelier.
enum ChipStateMessage { lit, guessed, undecided }

/// A clause, [values] of one kind held in [mode], read from [start] until [end] (excluded) of
/// [SearchRequestMessage.text]. [key] names it to decline it or to pick among its [candidates],
/// everything the words name alike when they name several. [steppedFrom] is the place typed when
/// the library has no photo of it and this is the region or country around it.
class ChipMessage {
  ChipMessage({
    required this.mode,
    required this.values,
    required this.start,
    required this.end,
    required this.key,
    required this.state,
    required this.candidates,
  });

  ModeMessage mode;
  List<PickMessage> values;
  int start;
  int end;
  String key;
  ChipStateMessage state;
  List<PickMessage> candidates;
  String? steppedFrom;
}

/// A name the words being typed may be heading for: choosing it sets [filter] and replaces the text
/// from [replaceFrom]; [photos] are those it holds.
class SuggestionMessage {
  SuggestionMessage({required this.filter, required this.label, required this.photos, required this.replaceFrom});

  FilterMessage filter;
  String label;
  int photos;
  int replaceFrom;
}

/// [text] is as typed; [chosen] are the clauses set by hand, at most one of each kind holding values
/// and one excluding them; [declined] the keys of readings taken back; [picks] the values, of one
/// kind, chosen for words several things are called, by their key.
class SearchRequestMessage {
  SearchRequestMessage({required this.text, required this.chosen, required this.declined, required this.picks});

  String text;
  List<ClauseMessage> chosen;
  List<String> declined;
  Map<String, List<FilterMessage>> picks;
}

enum SectionKindMessage { nearby, otherMatches }

/// Where a tier after the first begins in [SearchAnswerMessage.items].
class SectionMessage {
  SectionMessage({required this.start, required this.kind});

  int start;
  SectionKindMessage kind;
}

/// [chips] are the clauses read from the words. [items] are item IDs in order, a snapshot indexing
/// doesn't change; [indexingLeft] photos have no vector yet. [declined] are the readings taken back
/// that the words still hold: the rest are forgotten. [cantLoad]: Photo search couldn't load, or the
/// search failed in the host, and nothing else answered.
class SearchAnswerMessage {
  SearchAnswerMessage({
    required this.chips,
    required this.items,
    required this.sections,
    required this.cantLoad,
    required this.indexingLeft,
    required this.declined,
  });

  List<ChipMessage> chips;
  List<String> items;
  List<SectionMessage> sections;
  bool cantLoad;
  int indexingLeft;
  List<String> declined;
}

/// A place to pick, [name] as its chip labels it, qualified when two share a name.
class PlaceCountMessage {
  PlaceCountMessage({required this.id, required this.name, required this.count});

  String id;
  String name;
  int count;
}

/// A year with photos, and the item that stands for it.
class YearMessage {
  YearMessage({required this.year, required this.itemId});

  int year;
  String itemId;
}

/// [name] finds it; [maker] and [model] say it, [maker] null when its photos name none.
class CameraCountMessage {
  CameraCountMessage({required this.name, required this.count, required this.model});

  String name;
  int count;
  String? maker;
  String model;
}

/// A day of a search by date; [signature] moves when any of its tiles changes.
class SearchDayMessage {
  SearchDayMessage({required this.epochDay, required this.count, required this.signature});

  int epochDay;
  int count;
  int signature;
}

@HostApi()
abstract class SearchApi {
  /// Words fill the filters their names belong to; the rest match names, and what is in a photo once
  /// Photo search is ready. A request still running when a later one arrives stops with an error.
  @async
  SearchAnswerMessage search(SearchRequestMessage request);

  /// Stops the search still running, if any: its answer is no longer wanted.
  void cancelSearch();

  /// Names the words being typed may be heading for, best first; no model, so at every key.
  @async
  List<SuggestionMessage> suggest(String text);

  /// Opens the text tower ahead of a search when Photo search is ready; nothing otherwise.
  void prepareSearch();

  /// At most 200, most photos first.
  @async
  List<PlaceCountMessage> places();

  @async
  List<CameraCountMessage> cameras();

  /// Every year with photos, the newest first.
  @async
  List<YearMessage> years();

  /// The days of the photos [clauses] hold, by date.
  @async
  List<SearchDayMessage> days(List<ClauseMessage> clauses);

  /// The IDs of the photos [clauses] hold from [fromDay] until [untilDay] (excluded), in the
  /// timeline's order; the library's `itemsOf` reads them.
  @async
  List<String> between(List<ClauseMessage> clauses, int fromDay, int untilDay);
}
