// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../domain/models/photo_search.dart';
import '../../domain/models/scope.dart';
import '../../domain/models/search_query.dart';
import '../../domain/models/smart_features.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
import '../../providers/search_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/filter_pill.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/progress_line.dart';
import '../../ui/components/state_view.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../people/faces.dart';
import '../timeline/timeline_view.dart';
import 'search_filters.dart';

class SearchPage extends ConsumerStatefulWidget {
  const SearchPage({super.key});

  @override
  ConsumerState<SearchPage> createState() => _SearchPageState();
}

class _SearchPageState extends ConsumerState<SearchPage> {
  final _words = TextEditingController();

  String? _dateLabel;

  @override
  void dispose() {
    _words.dispose();
    super.dispose();
  }

  SearchQuery get _current =>
      (ref.read(searchProvider).query ?? const SearchQuery()).copyWith(words: _words.text.trim());

  void _set(SearchQuery query, {bool all = false}) => unawaited(ref.read(searchProvider.notifier).run(query, all: all));

  void _clearWords() {
    _words.clear();
    _set(_current);
  }

  void _tryExample(String words) {
    _words.text = words;
    FocusScope.of(context).unfocus();
    _set(_current);
  }

  @override
  Widget build(BuildContext context) {
    // Watched so the date sheet has the years at once.
    ref.watch(yearsProvider);
    final search = ref.watch(searchProvider);
    final ready = ref.watch(photoSearchReadyProvider);
    final current = (search.query ?? const SearchQuery()).copyWith(words: _words.text.trim());
    return Scaffold(
      appBar: AppBar(
        title: TextField(
          controller: _words,
          autofocus: true,
          textInputAction: TextInputAction.search,
          decoration: InputDecoration(
            hintText: ready == true ? context.l10n.searchHintDescribe : context.l10n.searchHint,
            border: InputBorder.none,
          ),
          onSubmitted: (_) => _set(_current),
        ),
        actions: [
          ListenableBuilder(
            listenable: _words,
            builder: (context, _) => _words.text.isEmpty
                ? const SizedBox.shrink()
                : IconButton(icon: const Icon(Icons.close), tooltip: context.l10n.searchClear, onPressed: _clearWords),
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
                    label: person.name ?? context.l10n.peopleNotNamedYet,
                    selected: true,
                    onSelected: (_) {},
                    onDeleted: () => _set(_current.copyWith(people: {...current.people}..remove(person.id))),
                  ),
                FilterPill(
                  icon: Icons.place_outlined,
                  label: current.place ?? context.l10n.searchPlace,
                  selected: current.place != null,
                  onSelected: (_) async {
                    final place = await pickFacet(context, facets: placesProvider, current: current.place);
                    if (place != null) _set(_current.copyWith(place: place));
                  },
                  onDeleted: () => _set(_current.copyWith(place: (null,))),
                ),
                FilterPill(
                  icon: Icons.photo_camera_outlined,
                  label: current.camera ?? context.l10n.searchCamera,
                  selected: current.camera != null,
                  onSelected: (_) async {
                    final camera = await pickFacet(context, facets: camerasProvider, current: current.camera);
                    if (camera != null) _set(_current.copyWith(camera: camera));
                  },
                  onDeleted: () => _set(_current.copyWith(camera: (null,))),
                ),
                FilterPill(
                  icon: Icons.calendar_today_outlined,
                  label: current.from == null ? context.l10n.searchDate : _dateLabel ?? context.l10n.searchDate,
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
                  label: current.types.isEmpty ? context.l10n.searchType : _types(context.l10n, current.types),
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
      body: Stack(
        children: [
          Column(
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
              Expanded(child: _body(search, ready)),
            ],
          ),
          if (search.searching) const Positioned(top: 0, left: 0, right: 0, child: _LateLine()),
        ],
      ),
    );
  }

  List<Person> _chosen(Set<String> ids) => [
    if (ids.isNotEmpty)
      for (final p in ref.watch(visiblePeopleProvider) ?? const <Person>[])
        if (ids.contains(p.id)) p,
  ];

  Widget _body(SearchState search, bool? ready) => switch (search.results) {
    SearchStart() => _start(search.examples, ready),
    SearchByName(:final scope) => _Results(scope: scope, emptyMessage: context.l10n.searchNothingMatchesMessage),
    SearchRanked(:final scope, :final indexingLeft) => _Results(
      scope: scope,
      emptyMessage: context.l10n.searchNothingMatchesDescribe,
      indexingLeft: indexingLeft,
    ),
    SearchCantLoad() => StateView.empty(
      icon: Icons.search_off,
      title: context.l10n.searchPhotoSearchCantLoad,
      action: AppButton(
        emphasis: ButtonEmphasis.plain,
        label: context.l10n.searchOpenPhotoSearch,
        onPressed: _openPhotoSearch,
      ),
    ),
  };

  void _openPhotoSearch() => unawaited(context.push(Routes.smartFeature(Feature.photoSearch)));

  Widget _start(List<SearchExample> examples, bool? ready) {
    final l10n = context.l10n;
    return ListView(
      children: [
        if (ready == true)
          ListenableBuilder(
            listenable: _words,
            builder: (context, _) => _words.text.trim().isNotEmpty
                ? const SizedBox.shrink()
                : Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      _Label(l10n.searchTryHeader),
                      for (final e in examples)
                        ListRow(
                          title: l10n.searchExample(e.name),
                          icon: Icons.search,
                          onTap: () => _tryExample(l10n.searchExample(e.name)),
                        ),
                      const Divider(height: Space.l),
                    ],
                  ),
          ),
        ListRow(
          title: l10n.searchRecentlyTaken,
          icon: Icons.schedule,
          onTap: () => _set(const SearchQuery(), all: true),
        ),
        ListRow(
          title: l10n.searchVideos,
          icon: Icons.videocam_outlined,
          onTap: () => _set(const SearchQuery(types: {SearchType.videos})),
        ),
        ListRow(title: l10n.searchFavorites, icon: Icons.favorite_border, onTap: () => context.push(Routes.favorites)),
        if (ready == false)
          Padding(
            padding: const EdgeInsets.only(top: Space.l),
            child: Center(
              child: TextButton(onPressed: _openPhotoSearch, child: Text(l10n.searchPhotoSearchLink)),
            ),
          ),
      ],
    );
  }
}

class _Label extends StatelessWidget {
  const _Label(this.text);

  final String text;

  @override
  Widget build(BuildContext context) => Padding(
    padding: const EdgeInsets.fromLTRB(Space.l, Space.m, Space.l, Space.s),
    child: Text(text, style: Theme.of(context).textTheme.labelMedium?.merge(context.textStyles.muted)),
  );
}

/// A wait too short to notice shows nothing; the content stays meanwhile.
class _LateLine extends StatefulWidget {
  const _LateLine();

  @override
  State<_LateLine> createState() => _LateLineState();
}

class _LateLineState extends State<_LateLine> {
  late final Timer _timer;
  bool _shown = false;

  @override
  void initState() {
    super.initState();
    _timer = Timer(const Duration(milliseconds: 400), () => setState(() => _shown = true));
  }

  @override
  void dispose() {
    _timer.cancel();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => _shown ? const ProgressLine(thin: true) : const SizedBox.shrink();
}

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
      for (final p in ref.watch(visiblePeopleProvider) ?? const <Person>[])
        if (!chosen.contains(p.id) && (words.isEmpty || (p.name?.toLowerCase().contains(words) ?? false))) p,
    ];
    if (people.isEmpty) return const SizedBox.shrink();
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        _Label(context.l10n.searchPeopleHeader),
        FaceStrip(
          items: people,
          face: (p) => p.cover,
          size: 56,
          caption: (p) => p.name,
          padding: const EdgeInsets.symmetric(horizontal: Space.l),
          onTap: (p) => onPicked(p.id, byName: words.isNotEmpty),
        ),
      ],
    );
  }
}

class _Results extends ConsumerWidget {
  const _Results({required this.scope, required this.emptyMessage, this.indexingLeft = 0});

  final Scope scope;
  final String emptyMessage;

  /// Photos Photo search hadn't compared yet, for ranked results.
  final int indexingLeft;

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
              if (count > 0) Text(context.l10n.searchResults(count), style: text.labelLarge),
              // Places and cameras come from details still being read.
              if (detailsLeft > 0) Text(context.l10n.searchIncomplete(detailsLeft), style: text.bodySmall),
              if (indexingLeft > 0) Text(context.l10n.searchIndexing(indexingLeft), style: text.bodySmall),
            ],
          ),
        ),
        Expanded(
          child: TimelineView(
            // A new search starts at its top, at the default size.
            key: ValueKey(scope),
            scope: scope,
            emptyTitle: context.l10n.searchNothingMatches,
            emptyMessage: emptyMessage,
          ),
        ),
      ],
    );
  }
}

String _types(AppLocalizations l10n, Set<SearchType> types) {
  final first = searchTypeName(l10n, SearchType.values.firstWhere(types.contains));
  return types.length == 1 ? first : l10n.searchTypesMore(first, types.length - 1);
}
