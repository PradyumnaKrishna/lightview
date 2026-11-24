// SPDX-License-Identifier: GPL-3.0-or-later

/// An item matches when it is any of the chosen.
enum SearchType { photos, videos, motionPhotos, livePhotos, raw, screenshots, panoramas }

/// A place or camera to filter by, with how many visible items it has.
typedef Facet = ({String name, int count});

/// Empty, it matches every visible item. It travels as text in a [Scope] key and a route, so
/// [encode] and [decode] must round-trip.
class SearchQuery {
  const SearchQuery({
    this.words = '',
    this.place,
    this.camera,
    this.from,
    this.until,
    this.types = const {},
    this.people = const {},
  });

  final String words;
  final String? place;
  final String? camera;
  final DateTime? from;
  final DateTime? until;
  final Set<SearchType> types;

  /// All must be in the item.
  final Set<String> people;

  bool get hasFilters => place != null || camera != null || from != null || types.isNotEmpty || people.isNotEmpty;

  /// Asks for nothing: no words, no filters.
  bool get isEmpty => words.isEmpty && !hasFilters;

  SearchQuery copyWith({
    String? words,
    (String?,)? place,
    (String?,)? camera,
    (DateTime?, DateTime?)? dates,
    Set<SearchType>? types,
    Set<String>? people,
  }) => SearchQuery(
    words: words ?? this.words,
    place: place == null ? this.place : place.$1,
    camera: camera == null ? this.camera : camera.$1,
    from: dates == null ? from : dates.$1,
    until: dates == null ? until : dates.$2,
    types: types ?? this.types,
    people: people ?? this.people,
  );

  String encode() => Uri(
    queryParameters: {
      if (words.isNotEmpty) 'q': words,
      'place': ?place,
      'camera': ?camera,
      if (from != null) 'from': _day(from!),
      if (until != null) 'until': _day(until!),
      if (types.isNotEmpty) 'type': (types.map((t) => t.name).toList()..sort()).join(','),
      if (people.isNotEmpty) 'people': (people.toList()..sort()).join(','),
    },
  ).query;

  static SearchQuery decode(String text) {
    final p = Uri.splitQueryString(text);
    return SearchQuery(
      words: p['q'] ?? '',
      place: p['place'],
      camera: p['camera'],
      from: p['from'] == null ? null : DateTime.parse('${p['from']}T00:00:00Z'),
      until: p['until'] == null ? null : DateTime.parse('${p['until']}T00:00:00Z'),
      types: {for (final name in (p['type'] ?? '').split(',')) ...SearchType.values.where((t) => t.name == name)},
      people: {
        for (final id in (p['people'] ?? '').split(','))
          if (id.isNotEmpty) id,
      },
    );
  }

  static String _day(DateTime d) => d.toIso8601String().substring(0, 10);

  @override
  bool operator ==(Object other) => other is SearchQuery && other.encode() == encode();

  @override
  int get hashCode => encode().hashCode;
}
