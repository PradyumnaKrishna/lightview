// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart' hide SearchController;
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/photo_search.dart';
import '../../domain/models/scope.dart';
import '../../domain/models/search_query.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../providers/search_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/late.dart';
import '../../ui/components/list_row.dart';
import '../../ui/components/page_scaffold.dart';
import '../../ui/components/progress_line.dart';
import '../../ui/components/state_view.dart';
import '../../ui/tokens.dart';
import '../timeline/timeline_view.dart';
import 'filter_bar.dart';
import 'search_filters.dart';
import 'search_start.dart';

/// Holds only the field's controller and focus; everything else is [searchProvider]'s. Opens
/// searching for [start] when given one, as a search of its own: the search it was opened over
/// stays as it was.
class SearchPage extends StatelessWidget {
  const SearchPage({super.key, this.start});

  final Pick? start;

  @override
  Widget build(BuildContext context) => switch (start) {
    null => const _Search(),
    final start => ProviderScope(
      overrides: [searchProvider.overrideWith(SearchController.new)],
      child: _Search(start: start),
    ),
  };
}

class _Search extends ConsumerStatefulWidget {
  const _Search({this.start});

  final Pick? start;

  @override
  ConsumerState<_Search> createState() => _SearchState();
}

class _SearchState extends ConsumerState<_Search> {
  final _words = TextEditingController();

  @override
  void initState() {
    super.initState();
    // After the first frame: a provider can't change while the widgets that watch it build.
    if (widget.start case final start?) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) unawaited(ref.read(searchProvider.notifier).add(start));
      });
    }
  }

  @override
  void dispose() {
    _words.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    // A command that changes the words (a suggestion or chip taking its words) writes them back;
    // typing doesn't, so the cursor and the keyboard's composing stay.
    ref.listen(searchProvider.select((s) => s.draft.text), (_, text) {
      if (_words.text != text) {
        _words.value = TextEditingValue(
          text: text,
          selection: TextSelection.collapsed(offset: text.length),
        );
      }
    });
    return PageScaffold(
      titleWidget: SearchField(controller: _words),
      actions: [
        ListenableBuilder(
          listenable: _words,
          builder: (context, _) => _words.text.isEmpty
              ? const SizedBox.shrink()
              : IconButton(
                  icon: const Icon(Icons.close),
                  tooltip: context.l10n.searchClear,
                  onPressed: () => unawaited(ref.read(searchProvider.notifier).clearWords()),
                ),
        ),
      ],
      body: const Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          FilterBar(),
          Expanded(
            child: Stack(
              children: [
                Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    TypingAssist(),
                    Expanded(child: SearchBody()),
                  ],
                ),
                Positioned(top: 0, left: 0, right: 0, child: SearchProgress()),
              ],
            ),
          ),
        ],
      ),
    );
  }
}

class SearchField extends ConsumerWidget {
  const SearchField({super.key, required this.controller});

  final TextEditingController controller;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final search = ref.read(searchProvider.notifier);
    return TextField(
      controller: controller,
      autofocus: true,
      textInputAction: TextInputAction.search,
      decoration: InputDecoration(
        hintText: ref.watch(photoSearchReadyProvider) ? context.l10n.searchHintDescribe : context.l10n.searchHint,
        border: InputBorder.none,
      ),
      onChanged: search.type,
      onSubmitted: (_) => unawaited(search.submit()),
    );
  }
}

/// While words are typed (not once searched), the names they may be heading for.
class TypingAssist extends ConsumerWidget {
  const TypingAssist({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final (text, searched, suggestions) = ref.watch(
      searchProvider.select((s) => (s.draft.text, s.searched, s.suggestions.names)),
    );
    if (text.trim().isEmpty || text == searched) return const SizedBox.shrink();
    final l10n = context.l10n;
    final search = ref.read(searchProvider.notifier);
    return Column(
      mainAxisSize: MainAxisSize.min,
      children: [
        for (final s in suggestions)
          if (s.pick.value.look(l10n, s.pick.label) case (:final icon, name: final label))
            ListRow(
              title: label,
              icon: icon,
              value: s.photos > 0 ? l10n.searchPhotos(s.photos) : null,
              onTap: () => unawaited(search.pick(s)),
            ),
      ],
    );
  }
}

class SearchBody extends ConsumerWidget {
  const SearchBody({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final view = ref.watch(searchProvider.select((s) => s.view));
    return switch (view) {
      SearchStart() => const SearchStartView(),
      SearchByDate(:final scope) => _Results(scope: scope, emptyMessage: context.l10n.searchNothingMatchesMessage),
      SearchRanked(:final scope, read: (text: _, :final answer)) => _Results(
        scope: scope,
        emptyMessage: context.l10n.searchNothingMatchesDescribe,
        indexingLeft: answer.indexingLeft,
        note: switch (answer.chips.whereType<TypedChip>().where((c) => c.steppedFrom != null).firstOrNull) {
          final c? => context.l10n.searchSteppedUp(
            c.steppedFrom!,
            c.held.picks.first.value.look(context.l10n, c.held.picks.first.label).name,
          ),
          null => null,
        },
      ),
      SearchCantLoad() => StateView.empty(
        icon: Icons.search_off,
        title: context.l10n.searchPhotoSearchCantLoad,
        action: AppButton(
          emphasis: ButtonEmphasis.plain,
          label: context.l10n.searchOpenPhotoSearch,
          onPressed: () => openPhotoSearch(context),
        ),
      ),
    };
  }
}

class SearchProgress extends ConsumerWidget {
  const SearchProgress({super.key});

  @override
  Widget build(BuildContext context, WidgetRef ref) => ref.watch(searchProvider.select((s) => s.searching))
      ? Late(
          child: Semantics(
            liveRegion: true,
            label: context.l10n.searchSearching,
            child: const ProgressLine(thin: true),
          ),
        )
      : const SizedBox.shrink();
}

class _Results extends ConsumerWidget {
  const _Results({required this.scope, required this.emptyMessage, this.indexingLeft = 0, this.note});

  final Scope scope;
  final String emptyMessage;

  /// Photos Photo search hadn't compared yet, for ranked results.
  final int indexingLeft;

  /// Why the results are for another place than the one typed.
  final String? note;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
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
              if (note != null) Text(note!, style: text.bodySmall),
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
