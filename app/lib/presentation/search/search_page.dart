// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../domain/models/scope.dart';
import '../../domain/models/search_query.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/filter_pill.dart';
import '../../ui/components/list_row.dart';
import '../../ui/format.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../people/people_text.dart';
import '../people/person_face.dart';
import '../timeline/timeline_view.dart';
import 'search_filters.dart';

/// Search: words and filters over the catalog on the phone, the
/// results in the timeline's grid. Before any search, quick links.
class SearchPage extends ConsumerStatefulWidget {
  const SearchPage({super.key});

  @override
  ConsumerState<SearchPage> createState() => _SearchPageState();
}

class _SearchPageState extends ConsumerState<SearchPage> {
  final _words = TextEditingController();

  /// Null before any search: the quick links show.
  SearchQuery? _query;

  /// How the date chip names the chosen range.
  String? _dateLabel;

  @override
  void dispose() {
    _words.dispose();
    super.dispose();
  }

  SearchQuery get _current => (_query ?? const SearchQuery()).copyWith(words: _words.text.trim());

  void _set(SearchQuery query) => setState(() => _query = query.isEmpty ? null : query);

  void _clearWords() {
    _words.clear();
    _set(_current);
  }

  @override
  Widget build(BuildContext context) {
    // Watched so the date sheet has the years at once.
    ref.watch(yearsProvider);
    final query = _query;
    final current = _current;
    return Scaffold(
      appBar: AppBar(
        title: TextField(
          controller: _words,
          autofocus: true,
          textInputAction: TextInputAction.search,
          decoration: const InputDecoration(hintText: 'Places, cameras, albums, file names', border: InputBorder.none),
          onSubmitted: (_) => _set(_current),
        ),
        actions: [
          ListenableBuilder(
            listenable: _words,
            builder: (context, _) => _words.text.isEmpty
                ? const SizedBox.shrink()
                : IconButton(icon: const Icon(Icons.close), tooltip: 'Clear', onPressed: _clearWords),
          ),
        ],
        bottom: PreferredSize(
          preferredSize: const Size.fromHeight(minTouchTarget + Space.s),
          child: SingleChildScrollView(
            scrollDirection: Axis.horizontal,
            padding: const EdgeInsets.symmetric(horizontal: Space.l),
            child: Row(
              spacing: Space.s,
              children: [
                for (final person in _chosen(current.people))
                  FilterPill(
                    leading: PersonFace(face: person.cover, size: IconSizes.small),
                    label: person.name ?? notNamedYet,
                    selected: true,
                    onSelected: (_) {},
                    onDeleted: () => _set(_current.copyWith(people: {...current.people}..remove(person.id))),
                  ),
                FilterPill(
                  icon: Icons.place_outlined,
                  label: current.place ?? 'Place',
                  selected: current.place != null,
                  onSelected: (_) async {
                    final place = await pickFacet(context, facets: placesProvider, current: current.place);
                    if (place != null) _set(_current.copyWith(place: place));
                  },
                  onDeleted: () => _set(_current.copyWith(place: (null,))),
                ),
                FilterPill(
                  icon: Icons.photo_camera_outlined,
                  label: current.camera ?? 'Camera',
                  selected: current.camera != null,
                  onSelected: (_) async {
                    final camera = await pickFacet(context, facets: camerasProvider, current: current.camera);
                    if (camera != null) _set(_current.copyWith(camera: camera));
                  },
                  onDeleted: () => _set(_current.copyWith(camera: (null,))),
                ),
                FilterPill(
                  icon: Icons.calendar_today_outlined,
                  label: current.from == null ? 'Date' : _dateLabel ?? 'Date',
                  selected: current.from != null,
                  onSelected: (_) async {
                    final picked = await pickDate(context, years: ref.read(yearsProvider).value ?? const []);
                    if (picked == null) return;
                    final (date,) = picked;
                    _dateLabel = date?.label;
                    _set(_current.copyWith(dates: (date?.from, date?.until)));
                  },
                  onDeleted: () => _set(_current.copyWith(dates: (null, null))),
                ),
                FilterPill(
                  icon: Icons.photo_library_outlined,
                  label: current.types.isEmpty ? 'Type' : _types(current.types),
                  selected: current.types.isNotEmpty,
                  onSelected: (_) async {
                    final picked = await pickTypes(context, current.types);
                    if (picked != null) _set(_current.copyWith(types: picked.$1 ?? const {}));
                  },
                  onDeleted: () => _set(_current.copyWith(types: const {})),
                ),
              ],
            ),
          ),
        ),
      ),
      body: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          ListenableBuilder(
            listenable: _words,
            builder: (context, _) => _PeopleRow(
              typed: _words.text.trim(),
              chosen: current.people,
              onPicked: (id, {required bool byName}) {
                // A name typed to find them was for them, not for file names.
                if (byName) _words.clear();
                _set(_current.copyWith(people: {..._current.people, id}));
              },
            ),
          ),
          Expanded(child: _body(query)),
        ],
      ),
    );
  }

  List<Person> _chosen(Set<String> ids) => [
    if (ids.isNotEmpty)
      for (final p in ref.watch(peopleProvider).value ?? const <Person>[])
        if (ids.contains(p.id)) p,
  ];

  /// Quick links before any search, then the results.
  Widget _body(SearchQuery? query) => query == null
      ? ListView(
          children: [
            ListRow(
              title: 'Recently taken',
              icon: Icons.schedule,
              onTap: () => setState(() => _query = const SearchQuery()),
            ),
            ListRow(
              title: 'Videos',
              icon: Icons.videocam_outlined,
              onTap: () => _set(const SearchQuery(types: {SearchType.videos})),
            ),
            ListRow(title: 'Favorites', icon: Icons.favorite_border, onTap: () => context.push(Routes.favorites)),
          ],
        )
      : _Results(scope: searchScope(query));
}

/// Search's People row: the faces of people not chosen yet,
/// or, while a name is being typed, those it matches; nothing while People is off.
class _PeopleRow extends ConsumerWidget {
  const _PeopleRow({required this.typed, required this.chosen, required this.onPicked});

  final String typed;
  final Set<String> chosen;
  final void Function(String id, {required bool byName}) onPicked;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    if (ref.watch(peopleOnProvider) != true) return const SizedBox.shrink();
    final words = typed.toLowerCase();
    final people = [
      for (final p in ref.watch(peopleProvider).value ?? const <Person>[])
        if (!p.hidden && !chosen.contains(p.id) && (words.isEmpty || (p.name?.toLowerCase().contains(words) ?? false)))
          p,
    ];
    if (people.isEmpty) return const SizedBox.shrink();
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(Space.l, Space.m, Space.l, Space.s),
          child: Text('PEOPLE', style: Theme.of(context).textTheme.labelMedium?.merge(context.textStyles.muted)),
        ),
        SingleChildScrollView(
          scrollDirection: Axis.horizontal,
          padding: const EdgeInsets.symmetric(horizontal: Space.l),
          child: Row(
            crossAxisAlignment: CrossAxisAlignment.start,
            spacing: Space.l,
            children: [
              for (final p in people)
                FaceWithCaption(
                  face: p.cover,
                  size: 56,
                  caption: p.name ?? '',
                  onTap: () => onPicked(p.id, byName: words.isNotEmpty),
                ),
            ],
          ),
        ),
      ],
    );
  }
}

class _Results extends ConsumerWidget {
  const _Results({required this.scope});

  final Scope scope;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final count = ref.watch(daysProvider(scope)).value?.fold(0, (sum, d) => sum + d.count) ?? 0;
    final detailsLeft = ref.watch(statusProvider.select((s) => s.value?.detailsLeft ?? 0));
    final text = Theme.of(context).textTheme;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, 0),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              if (count > 0) Text(_results(count), style: text.labelLarge),
              // Places and cameras come from details still being read (Google Photos says so too).
              if (detailsLeft > 0) Text(_incomplete(detailsLeft), style: text.bodySmall),
            ],
          ),
        ),
        Expanded(
          child: TimelineView(
            // A new search starts at its top, at the default size.
            key: ValueKey(scope),
            scope: scope,
            emptyTitle: 'Nothing matches',
            emptyMessage: 'Words match file names, folders, cameras, places and album names.',
          ),
        ),
      ],
    );
  }
}

String _results(int n) => n == 1 ? '1 result' : '${formatCount(n)} results';

/// "Photos", or "Photos +2" for several.
String _types(Set<SearchType> types) {
  final first = SearchType.values.firstWhere(types.contains);
  return types.length == 1 ? searchTypeName(first) : '${searchTypeName(first)} +${types.length - 1}';
}

/// "Still reading 1,204 photos' details: places and cameras may be missing".
String _incomplete(int left) =>
    'Still reading ${formatCount(left)} photos\' details: places and cameras may be missing';
