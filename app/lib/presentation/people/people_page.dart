// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/progress_line.dart';
import '../../ui/components/section_header.dart';
import '../../ui/components/state_view.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../settings/backup_text.dart';
import '../smart_features/smart_features_text.dart';
import 'faces.dart';
import 'people_actions.dart';
import 'people_gate.dart';
import 'people_text.dart';
import 'person_picker.dart';

class PeoplePage extends ConsumerWidget {
  const PeoplePage({super.key, this.all = false});

  final bool all;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    void open(Person p) => context.push(Routes.person(p.id));
    return Scaffold(
      appBar: AppBar(
        title: Text(all ? 'All people' : 'People'),
        actions: [
          if (!all)
            PopupMenuButton<String>(
              onSelected: context.push,
              itemBuilder: (_) => const [
                PopupMenuItem(value: Routes.hidePeople, child: Text('Hide people')),
                PopupMenuItem(value: Routes.mergePeople, child: Text('Merge people')),
              ],
            ),
        ],
      ),
      body: PeopleGate(
        builder: (context, _) {
          final shown = ref.watch(visiblePeopleProvider) ?? const <Person>[];
          if (shown.isEmpty) {
            return const Column(
              children: [
                _Finding(),
                Expanded(
                  child: StateView.empty(
                    icon: Icons.people_outline,
                    title: 'No people yet',
                    message: 'Faces show here as they\'re found. You can keep using Light View.',
                  ),
                ),
              ],
            );
          }
          final named = [
            for (final p in shown)
              if (p.name != null) p,
          ];
          final strangers = [
            for (final p in shown)
              if (p.name == null && p.photos >= _bigGroup) p,
          ].take(_strangers).toList();
          return CustomScrollView(
            slivers: [
              if (all)
                FaceGrid(items: shown, face: (p) => p.cover, caption: (p) => p.name, label: notNamedYet, onTap: open)
              else ...[
                const SliverToBoxAdapter(child: _Finding()),
                if (named.isNotEmpty) FaceGrid(items: named, face: (p) => p.cover, caption: (p) => p.name, onTap: open),
                const SliverToBoxAdapter(child: _ReviewAll()),
                if (strangers.isNotEmpty) ...[
                  const SliverToBoxAdapter(child: SectionHeader('Do you know them?')),
                  FaceGrid(
                    items: strangers,
                    face: (p) => p.cover,
                    label: notNamedYet,
                    onTap: (p) => _whoIs(context, p),
                  ),
                ],
                if (shown.length > named.length + strangers.length)
                  SliverToBoxAdapter(
                    child: Center(
                      child: AppButton(
                        emphasis: ButtonEmphasis.plain,
                        onPressed: () => context.push(Routes.allPeople),
                        label: 'View all (${formatCount(shown.length)})',
                      ),
                    ),
                  ),
              ],
              SliverPadding(padding: EdgeInsets.only(bottom: MediaQuery.paddingOf(context).bottom + Space.l)),
            ],
          );
        },
      ),
    );
  }

  Future<void> _whoIs(BuildContext context, Person group) async {
    final pick = await pickPerson(
      context,
      face: group.cover,
      onDontKnow: () => hidePerson(context, group, close: false),
    );
    if (pick != null && context.mounted) await nameGroup(context, group.id, pick);
  }
}

const _strangers = 6;

class _ReviewAll extends ConsumerWidget {
  const _ReviewAll();

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final count = ref.watch(questionCountProvider).value ?? 0;
    if (count == 0) return const SizedBox.shrink();
    return Padding(
      padding: const EdgeInsets.symmetric(horizontal: Space.l, vertical: Space.s),
      child: SizedBox(
        width: double.infinity,
        child: AppButton(
          emphasis: ButtonEmphasis.secondary,
          onPressed: () => context.push(Routes.reviewAll),
          label: 'Review all · ${count == 1 ? '1 question' : '${formatCount(count)} questions'}',
        ),
      ),
    );
  }
}

class _Finding extends ConsumerWidget {
  const _Finding();

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final people = ref.watch(peopleFeatureProvider);
    if (people == null || people.left == 0) return const SizedBox.shrink();
    final wait = ref.watch(analysisStageProvider)?.waiting;
    final text = Theme.of(context).textTheme;
    // Flat and as rounded as Library's tiles, the page's grey step alone setting it apart.
    return Card(
      color: context.palette.surface,
      elevation: 0,
      shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(Radii.l)),
      margin: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, Space.s),
      child: Padding(
        padding: const EdgeInsets.all(Space.l),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          spacing: Space.s,
          children: [
            Row(
              spacing: Space.l,
              children: [
                Expanded(child: Text(analysisTitle(people), style: text.titleMedium)),
                Text(percentText(fractionDone(people.left, people.total)), style: text.bodyMedium),
              ],
            ),
            ProgressLine(value: people.total > 0 ? fractionDone(people.left, people.total) : null),
            if (wait != null) Text(stageWaitText(wait), style: context.textStyles.muted),
          ],
        ),
      ),
    );
  }
}

const _bigGroup = 10;
