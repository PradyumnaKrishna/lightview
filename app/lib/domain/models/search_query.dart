// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math';

/// An item matches when it is any of the chosen.
enum SearchType { photos, videos, motionPhotos, livePhotos, raw, screenshots, panoramas }

/// In the order the search screen's chips come.
enum SearchKind { person, place, dates, camera, type, collection }

/// Where a search can look. What is in the [archive] or the [trash] is found only when one is chosen.
enum SearchCollection { favorites, archive, trash }

/// [all]: every value holds (people together); [any]: one of them ("goa or kerala"); [none]: none of
/// them ("not screenshots").
enum SearchMode { all, any, none }

enum Season { spring, summer, monsoon, autumn, winter }

enum Month { january, february, march, april, may, june, july, august, september, october, november, december }

/// A value a search can hold photos to, by ID, as the engine's `Filter`; what it is called travels
/// beside it ([Pick]). Equal by value, so filters key sets and maps.
sealed class SearchFilter {
  const SearchFilter();

  SearchKind get kind;
}

final class PersonFilter extends SearchFilter {
  const PersonFilter(this.id);

  final String id;

  @override
  SearchKind get kind => SearchKind.person;

  @override
  bool operator ==(Object other) => other is PersonFilter && other.id == id;

  @override
  int get hashCode => Object.hash(PersonFilter, id);
}

/// A row of the catalog's places: a country, region, district, city or locality.
final class PlaceFilter extends SearchFilter {
  const PlaceFilter(this.id);

  final String id;

  @override
  SearchKind get kind => SearchKind.place;

  @override
  bool operator ==(Object other) => other is PlaceFilter && other.id == id;

  @override
  int get hashCode => Object.hash(PlaceFilter, id);
}

/// Wall-clock days held in UTC fields, [to] included.
final class DaysFilter extends SearchFilter {
  DaysFilter(this.from, this.to) : assert(!to.isBefore(from) && from.isUtc && to.isUtc);

  /// From the same day [months] back, or that month's last day: 31 March less a month is 28 February, not 3 March.
  factory DaysFilter.lastMonths(int months, DateTime today) {
    final lastDay = DateTime.utc(today.year, today.month - months + 1, 0).day;
    return DaysFilter(DateTime.utc(today.year, today.month - months, min(today.day, lastDay)), today);
  }

  final DateTime from;
  final DateTime to;

  @override
  SearchKind get kind => SearchKind.dates;

  @override
  bool operator ==(Object other) => other is DaysFilter && other.from == from && other.to == to;

  @override
  int get hashCode => Object.hash(DaysFilter, from, to);
}

/// A season each year, as it falls where a photo was taken; [year] narrows it to one, a season that
/// spans New Year belonging to the year it starts in.
final class SeasonFilter extends SearchFilter {
  const SeasonFilter(this.season, {this.year});

  final Season season;
  final int? year;

  @override
  SearchKind get kind => SearchKind.dates;

  @override
  bool operator ==(Object other) => other is SeasonFilter && other.season == season && other.year == year;

  @override
  int get hashCode => Object.hash(SeasonFilter, season, year);
}

/// A month each year, or of [year].
final class MonthFilter extends SearchFilter {
  const MonthFilter(this.month, {this.year});

  final Month month;
  final int? year;

  @override
  SearchKind get kind => SearchKind.dates;

  @override
  bool operator ==(Object other) => other is MonthFilter && other.month == month && other.year == year;

  @override
  int get hashCode => Object.hash(MonthFilter, month, year);
}

/// By its make and model, as the cameras facet names it.
final class CameraFilter extends SearchFilter {
  const CameraFilter(this.name);

  final String name;

  @override
  SearchKind get kind => SearchKind.camera;

  @override
  bool operator ==(Object other) => other is CameraFilter && other.name == name;

  @override
  int get hashCode => Object.hash(CameraFilter, name);
}

final class TypeFilter extends SearchFilter {
  const TypeFilter(this.type);

  final SearchType type;

  @override
  SearchKind get kind => SearchKind.type;

  @override
  bool operator ==(Object other) => other is TypeFilter && other.type == type;

  @override
  int get hashCode => Object.hash(TypeFilter, type);
}

final class CollectionFilter extends SearchFilter {
  const CollectionFilter(this.collection);

  final SearchCollection collection;

  @override
  SearchKind get kind => SearchKind.collection;

  @override
  bool operator ==(Object other) => other is CollectionFilter && other.collection == collection;

  @override
  int get hashCode => Object.hash(CollectionFilter, collection);
}

/// One condition on a search's photos: values of one kind, combined by [mode]. Clauses hold together.
class Clause {
  Clause(this.values, this.mode) : assert(values.isNotEmpty && values.every((v) => v.kind == values.first.kind));

  /// [value] alone, with the mode a hand-set clause of its kind has: people together, else any.
  Clause.of(SearchFilter value) : this([value], handMode(value.kind));

  final List<SearchFilter> values;
  final SearchMode mode;

  SearchKind get kind => values.first.kind;

  /// The mode a clause of [kind] set by hand takes unless told otherwise.
  static SearchMode handMode(SearchKind kind) => kind == SearchKind.person ? SearchMode.all : SearchMode.any;

  @override
  bool operator ==(Object other) =>
      other is Clause &&
      other.mode == mode &&
      other.values.length == values.length &&
      other.values.toSet().containsAll(values);

  @override
  int get hashCode => Object.hash(mode, Object.hashAllUnordered(values));
}

/// Where [clauses] look besides everything shown.
Set<SearchCollection> collectionsOf(Iterable<Clause> clauses) => {
  for (final c in clauses)
    if (c.mode != SearchMode.none)
      for (final v in c.values)
        if (v is CollectionFilter) v.collection,
};

/// A value with the name it is shown by, a person's full name, qualified when two share a name ("Paris ·
/// Texas"); null when the app words it from the filter (dates, types, collections) or a person has no name.
typedef Pick = ({SearchFilter value, String? label});

/// A clause with the name of each of its values, as a chip shows it.
final class PickedClause {
  PickedClause(this.picks, this.mode)
    : assert(picks.isNotEmpty && picks.every((p) => p.value.kind == picks.first.value.kind));

  final List<Pick> picks;
  final SearchMode mode;

  SearchKind get kind => picks.first.value.kind;

  Clause get clause => Clause([for (final p in picks) p.value], mode);
}

/// A camera with its photos: [name] finds it, [maker] and [model] say it, [maker] null when its photos name none.
typedef CameraCount = ({String name, int count, String? maker, String model});

/// A value a picker offers, with the photos it holds.
typedef PickCount = ({Pick pick, int count});
