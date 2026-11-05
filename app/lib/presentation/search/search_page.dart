// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/scope.dart';
import '../../domain/models/search_query.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/filter_pill.dart';
import '../../ui/components/list_row.dart';
import '../../ui/tokens.dart';
import '../timeline/timeline_view.dart';
import 'search_filters.dart';
import 'search_strings.dart';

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
          decoration: const InputDecoration(hintText: SearchStrings.hint, border: InputBorder.none),
          onSubmitted: (_) => _set(_current),
        ),
        actions: [
          ListenableBuilder(
            listenable: _words,
            builder: (context, _) => _words.text.isEmpty
                ? const SizedBox.shrink()
                : IconButton(icon: const Icon(Icons.close), tooltip: SearchStrings.clearWords, onPressed: _clearWords),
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
                FilterPill(
                  icon: Icons.place_outlined,
                  label: current.place ?? SearchStrings.place,
                  selected: current.place != null,
                  onSelected: (_) async {
                    final place = await pickFacet(context, facets: placesProvider, current: current.place);
                    if (place != null) _set(_current.copyWith(place: (place,)));
                  },
                  onDeleted: () => _set(_current.copyWith(place: (null,))),
                ),
                FilterPill(
                  icon: Icons.photo_camera_outlined,
                  label: current.camera ?? SearchStrings.camera,
                  selected: current.camera != null,
                  onSelected: (_) async {
                    final camera = await pickFacet(context, facets: camerasProvider, current: current.camera);
                    if (camera != null) _set(_current.copyWith(camera: (camera,)));
                  },
                  onDeleted: () => _set(_current.copyWith(camera: (null,))),
                ),
                FilterPill(
                  icon: Icons.calendar_today_outlined,
                  label: current.from == null ? SearchStrings.date : _dateLabel ?? SearchStrings.date,
                  selected: current.from != null,
                  onSelected: (_) async {
                    final date = await pickDate(context, years: ref.read(yearsProvider).value ?? const []);
                    if (date == null) return;
                    _dateLabel = date.label;
                    _set(_current.copyWith(dates: (date.from, date.until)));
                  },
                  onDeleted: () => _set(_current.copyWith(dates: (null, null))),
                ),
                FilterPill(
                  icon: Icons.photo_library_outlined,
                  label: current.types.isEmpty ? SearchStrings.type : SearchStrings.types(current.types),
                  selected: current.types.isNotEmpty,
                  onSelected: (_) async {
                    final types = await pickTypes(context, current.types);
                    if (types != null) _set(_current.copyWith(types: types));
                  },
                  onDeleted: () => _set(_current.copyWith(types: const {})),
                ),
              ],
            ),
          ),
        ),
      ),
      body: query == null
          ? ListView(
              children: [
                ListRow(
                  title: SearchStrings.recent,
                  icon: Icons.schedule,
                  onTap: () => setState(() => _query = const SearchQuery()),
                ),
                ListRow(
                  title: SearchStrings.videos,
                  icon: Icons.videocam_outlined,
                  onTap: () => _set(const SearchQuery(types: {SearchType.videos})),
                ),
                ListRow(
                  title: SearchStrings.favorites,
                  icon: Icons.favorite_border,
                  onTap: () => context.push(Routes.favorites),
                ),
              ],
            )
          : _Results(scope: searchScope(query)),
    );
  }
}

class _Results extends ConsumerWidget {
  const _Results({required this.scope});

  final Scope scope;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final count = ref.watch(daysProvider(scope)).value?.fold(0, (sum, d) => sum + d.count) ?? 0;
    final detailsLeft = ref.watch(statusProvider).value?.detailsLeft ?? 0;
    final text = Theme.of(context).textTheme;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Padding(
          padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, 0),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              if (count > 0) Text(SearchStrings.results(count), style: text.labelLarge),
              // Places and cameras come from details still being read (Google Photos says so too).
              if (detailsLeft > 0) Text(SearchStrings.incomplete(detailsLeft), style: text.bodySmall),
            ],
          ),
        ),
        Expanded(
          child: TimelineView(
            // A new search starts at its top, at the default size.
            key: ValueKey(scope),
            scope: scope,
            emptyTitle: SearchStrings.nothing,
            emptyMessage: SearchStrings.nothingMessage,
          ),
        ),
      ],
    );
  }
}
