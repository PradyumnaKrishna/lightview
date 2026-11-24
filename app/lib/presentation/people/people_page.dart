// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/library_status.dart';
import '../../domain/models/people.dart';
import '../../domain/models/settings.dart';
import '../../providers/engine_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/state_view.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../settings/backup_text.dart';
import 'people_gate.dart';
import 'people_grid.dart';
import 'people_text.dart';

/// People: named people with their names, then "Not named yet": groups
/// in [bigGroup] photos or more, faces only; each by most photos, three across, and Show all
/// for the rest. With [all], Show all itself: every group nobody named, from 2 photos.
/// ⌕ filters by name; ⋮ opens Hide people and Merge people. Hidden people are left out.
/// While nobody is named and there are five big groups, the Who's who? card offers to
/// name them, until it is closed.
class PeoplePage extends ConsumerStatefulWidget {
  const PeoplePage({super.key, this.all = false});

  final bool all;

  @override
  ConsumerState<PeoplePage> createState() => _PeoplePageState();
}

/// The fewest photos a group not named yet is in to show on People itself.
const bigGroup = 10;

class _PeoplePageState extends ConsumerState<PeoplePage> {
  final _filter = TextEditingController();
  bool _filtering = false;

  @override
  void dispose() {
    _filter.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(
      title: _filtering
          ? TextField(
              controller: _filter,
              autofocus: true,
              decoration: const InputDecoration(hintText: 'Names', border: InputBorder.none),
              onChanged: (_) => setState(() {}),
            )
          : Text(widget.all ? notNamedYet : 'People'),
      actions: [
        if (!widget.all) ...[
          IconButton(
            icon: Icon(_filtering ? Icons.close : Icons.search),
            tooltip: _filtering ? 'Clear' : 'Find by name',
            onPressed: () => setState(() {
              _filtering = !_filtering;
              _filter.clear();
            }),
          ),
          PopupMenuButton<String>(
            onSelected: context.push,
            itemBuilder: (_) => const [
              PopupMenuItem(value: Routes.hidePeople, child: Text('Hide people')),
              PopupMenuItem(value: Routes.mergePeople, child: Text('Merge people')),
            ],
          ),
        ],
      ],
    ),
    body: PeopleGate(
      builder: (context, everyone) {
        final shown = [
          for (final p in everyone)
            if (!p.hidden) p,
        ];
        if (shown.isEmpty) {
          return const StateView.empty(
            icon: Icons.people_outline,
            title: 'No people yet',
            message: 'Faces show here as photos are analysed.',
          );
        }
        final groups = [
          for (final p in shown)
            if (p.name == null) p,
        ];
        if (widget.all) {
          return CustomScrollView(
            slivers: [
              PeopleGrid(people: groups, captions: false, onTap: _open),
              SliverPadding(padding: EdgeInsets.only(bottom: MediaQuery.paddingOf(context).bottom + Space.l)),
            ],
          );
        }
        final typed = _filter.text.trim().toLowerCase();
        final named = [
          for (final p in shown)
            if (p.name case final name? when name.toLowerCase().contains(typed)) p,
        ];
        // Someone not named can't be found by a name.
        final big = typed.isEmpty
            ? [
                for (final p in groups)
                  if (p.photos >= bigGroup) p,
              ]
            : const <Person>[];
        final anyNamed = shown.any((p) => p.name != null);
        return CustomScrollView(
          slivers: [
            const SliverToBoxAdapter(child: _Finding()),
            if (!anyNamed && big.length >= 5 && ref.watch(settingsProvider).value?.whosWhoClosed == false)
              const SliverToBoxAdapter(child: _WhosWhoCard()),
            if (named.isEmpty && big.isEmpty && typed.isNotEmpty)
              const SliverFillRemaining(
                hasScrollBody: false,
                child: StateView.empty(icon: Icons.search_off, title: 'No one by that name'),
              ),
            if (named.isNotEmpty) PeopleGrid(people: named, captions: true, onTap: _open),
            if (big.isNotEmpty) ...[
              SliverToBoxAdapter(
                child: Padding(
                  padding: const EdgeInsets.fromLTRB(Space.l, Space.xl, Space.l, Space.s),
                  child: Text(
                    'NOT NAMED YET',
                    style: Theme.of(context).textTheme.labelMedium?.merge(context.textStyles.muted),
                  ),
                ),
              ),
              PeopleGrid(people: big, captions: false, onTap: _open),
            ],
            if (typed.isEmpty && groups.length > big.length)
              SliverToBoxAdapter(
                child: Center(
                  child: AppButton(
                    emphasis: ButtonEmphasis.plain,
                    onPressed: () => context.push(Routes.allPeople),
                    label: 'Show all (${formatCount(groups.length)})',
                  ),
                ),
              ),
            SliverPadding(padding: EdgeInsets.only(bottom: MediaQuery.paddingOf(context).bottom + Space.l)),
          ],
        );
      },
    ),
  );

  void _open(Person p) => context.push(Routes.person(p.id));
}

/// Who's who?: an offer to name the biggest groups, with Start, and ✕ to close it for good.
class _WhosWhoCard extends ConsumerWidget {
  const _WhosWhoCard();

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final text = Theme.of(context).textTheme;
    return Padding(
      padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, Space.s),
      child: Card(
        color: context.palette.surface,
        child: Padding(
          padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.s, Space.l),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Row(
                children: [
                  Expanded(child: Text("Who's who?", style: text.titleMedium)),
                  IconButton(
                    icon: const Icon(Icons.close),
                    tooltip: 'Close',
                    onPressed: () =>
                        unawaited(ref.read(settingsClientProvider).updateSettings(const SetWhosWhoClosed())),
                  ),
                ],
              ),
              Padding(
                padding: const EdgeInsets.only(right: Space.s, bottom: Space.m),
                child: Text(
                  'Name the people you see most, and their other photos find them.',
                  style: context.textStyles.muted,
                ),
              ),
              AppButton(onPressed: () => context.push(Routes.whosWho), label: 'Start'),
            ],
          ),
        ),
      ),
    );
  }
}

/// "Finding faces · 3,120 photos left" and what analysis waits for, while it has work.
class _Finding extends ConsumerWidget {
  const _Finding();

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final analysis = ref.watch(
      statusProvider.select((s) => s.value?.stages.where((s) => s.stage == Stage.analysis).firstOrNull),
    );
    final left = analysis?.left;
    if (analysis == null || left == null || left == 0) return const SizedBox.shrink();
    final text = Theme.of(context).textTheme;
    return Padding(
      padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, Space.s),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text('Finding faces · ${_photosLeft(left)}', style: text.bodyMedium),
          if (analysis.waiting case final wait?)
            Text(stageWaitText(wait), style: text.bodySmall?.copyWith(color: context.palette.muted)),
        ],
      ),
    );
  }
}

/// "3,120 photos left".
String _photosLeft(int n) => n == 1 ? '1 photo left' : '${formatCount(n)} photos left';
