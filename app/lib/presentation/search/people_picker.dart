// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/people.dart';
import '../../domain/models/search_query.dart';
import '../../l10n/l10n.dart';
import '../../providers/people_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/bottom_actions.dart';
import '../../ui/components/faces.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/section_header.dart';
import '../../ui/tokens.dart';
import 'search_filters.dart';

/// A full-screen checklist of people, as a long list with a search field needs the height and the
/// keyboard. Gives back [Chosen] with everyone checked, [chosen] at first, and the [mode] they hold
/// in, or null when closed. Opened on [query], it lists only those it names and [matching] (a typo
/// the engine read) until the field is cleared.
Future<Picked?> pickPeople(
  BuildContext context, {
  required List<Pick> chosen,
  required SearchMode mode,
  String query = '',
  List<Pick> matching = const [],
}) => showDialog<Picked>(
  // Its own bars keep clear of the system's: inset, the page shows through behind the navigation bar.
  useSafeArea: false,
  context: context,
  builder: (_) => _PeoplePicker(chosen: chosen, mode: mode, query: query, matching: matching),
);

class _PeoplePicker extends ConsumerStatefulWidget {
  const _PeoplePicker({required this.chosen, required this.mode, required this.query, required this.matching});

  final List<Pick> chosen;
  final SearchMode mode;
  final String query;
  final List<Pick> matching;

  @override
  ConsumerState<_PeoplePicker> createState() => _PeoplePickerState();
}

class _PeoplePickerState extends ConsumerState<_PeoplePicker> {
  late final _search = TextEditingController(text: widget.query);

  /// In the order chosen, which the chip's label keeps.
  late final Map<SearchFilter, Pick> _chosen = {for (final p in widget.chosen) p.value: p};

  late final Set<SearchFilter> _matching = {for (final p in widget.matching) p.value};

  late var _mode = widget.mode == SearchMode.any ? SearchMode.any : SearchMode.all;

  @override
  void dispose() {
    _search.dispose();
    super.dispose();
  }

  void _toggle(Person p) => setState(() {
    final key = PersonFilter(p.id);
    if (_chosen.remove(key) == null) _chosen[key] = (value: key, label: p.name);
  });

  @override
  Widget build(BuildContext context) {
    final l10n = context.l10n;
    final everyone = ref.watch(visiblePeopleProvider) ?? const <Person>[];
    return Dialog.fullscreen(
      child: PageScaffold(
        close: true,
        title: l10n.searchPeopleChosen(_chosen.length),
        actions: [
          AppButton(
            emphasis: ButtonEmphasis.plain,
            onPressed: () => Navigator.pop(context, Chosen(_chosen.values.toList(), mode: _mode)),
            label: l10n.commonDone,
          ),
        ],
        // Always shown, so how several hold together is never a surprise; it matters from two on.
        bottomBar: BottomActions(
          leading: ExcludeSemantics(child: Text(l10n.searchPeopleWith)),
          children: [
            SegmentedButton<SearchMode>(
              segments: [
                for (final (mode, label) in [
                  (SearchMode.all, l10n.searchPeopleAllOf),
                  (SearchMode.any, l10n.searchPeopleAnyOf),
                ])
                  ButtonSegment(
                    value: mode,
                    label: Text(label, semanticsLabel: l10n.searchPeopleMode(mode.name)),
                  ),
              ],
              selected: {_mode},
              showSelectedIcon: false,
              onSelectionChanged: _chosen.length < 2 ? null : (mode) => setState(() => _mode = mode.single),
            ),
          ],
        ),
        body: Column(
          children: [
            Padding(
              padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, Space.s),
              child: TextField(
                controller: _search,
                decoration: InputDecoration(prefixIcon: const Icon(Icons.search), hintText: l10n.peopleSearch),
              ),
            ),
            Expanded(
              child: ListenableBuilder(
                listenable: _search,
                builder: (context, _) {
                  final query = _search.text.trim();
                  bool matches(Person p) =>
                      (p.name != null && nameMatches(p.name!, query)) ||
                      (query == widget.query.trim() && _matching.contains(PersonFilter(p.id)));
                  final named = everyone.where((p) => p.name != null);
                  final matched = [if (query.isNotEmpty) ...everyone.where(matches)];
                  final rest = [if (query.isEmpty) ...named];
                  final unnamed = [
                    if (query.isEmpty)
                      for (final p in everyone)
                        if (p.name == null) p,
                  ];
                  return ListView(
                    children: [
                      if (matched.isNotEmpty) ...[
                        SectionHeader(l10n.searchPeopleMatching(query)),
                        for (final p in matched) _row(context, p),
                      ],
                      for (final p in rest) _row(context, p),
                      if (unnamed.isNotEmpty) SectionHeader(l10n.peopleNotNamedYet),
                      for (final p in unnamed) _row(context, p),
                    ],
                  );
                },
              ),
            ),
          ],
        ),
      ),
    );
  }

  Widget _row(BuildContext context, Person p) {
    final l10n = context.l10n;
    return ListRow.checkbox(
      leading: PersonFace(face: p.cover, size: FaceSizes.row),
      title: p.name ?? l10n.peopleNotNamedYet,
      subtitle: l10n.peoplePhotos(p.photos),
      checked: _chosen.containsKey(PersonFilter(p.id)),
      onTap: () => _toggle(p),
    );
  }
}
