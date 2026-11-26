// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../domain/models/smart_features.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/section_header.dart';
import '../../ui/components/state_view.dart';
import '../../ui/format.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../settings/backup_text.dart';
import 'faces.dart';
import 'people_gate.dart';
import 'people_text.dart';

/// People; with [all], its Show all: every group nobody named.
class PeoplePage extends ConsumerWidget {
  const PeoplePage({super.key, this.all = false});

  final bool all;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    void open(Person p) => context.push(Routes.person(p.id));
    return Scaffold(
      appBar: AppBar(
        title: Text(all ? notNamedYet : 'People'),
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
            return const StateView.empty(
              icon: Icons.people_outline,
              title: 'No people yet',
              message: 'Faces show here as photos are analysed.',
            );
          }
          final named = [
            for (final p in shown)
              if (p.name != null) p,
          ];
          final groups = [
            for (final p in shown)
              if (p.name == null) p,
          ];
          final big = [
            for (final p in groups)
              if (p.photos >= bigGroup) p,
          ];
          return CustomScrollView(
            slivers: [
              if (all)
                FaceGrid(items: groups, face: (p) => p.cover, label: notNamedYet, onTap: open)
              else ...[
                const SliverToBoxAdapter(child: _Finding()),
                if (named.isNotEmpty) FaceGrid(items: named, face: (p) => p.cover, caption: (p) => p.name, onTap: open),
                const SliverToBoxAdapter(child: _ReviewAll()),
                if (big.isNotEmpty) ...[
                  const SliverToBoxAdapter(child: SectionHeader(notNamedYet)),
                  FaceGrid(items: big, face: (p) => p.cover, label: notNamedYet, onTap: open),
                ],
                if (groups.length > big.length)
                  SliverToBoxAdapter(
                    child: Center(
                      child: AppButton(
                        emphasis: ButtonEmphasis.plain,
                        onPressed: () => context.push(Routes.allPeople),
                        label: 'Show all (${formatCount(groups.length)})',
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
}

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
          emphasis: ButtonEmphasis.tonal,
          onPressed: () => context.push(Routes.reviewAll),
          label: 'Review all · ${count == 1 ? '1 question' : '${formatCount(count)} questions'}',
        ),
      ),
    );
  }
}

/// "Finding faces · 3,120 photos left" while the first pass runs, then a quieter "Looking
/// closer · 3,120 photos left" while the deeper pass does; and what analysis waits for.
class _Finding extends ConsumerWidget {
  const _Finding();

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final people = ref.watch(
      smartFeaturesProvider.select((all) => all.value?.where((f) => f.feature == Feature.people).firstOrNull),
    );
    if (people == null || people.left == 0) return const SizedBox.shrink();
    final analysis = ref.watch(analysisStageProvider);
    final text = Theme.of(context).textTheme;
    final muted = context.palette.muted;
    return Padding(
      padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, Space.s),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          if (people.firstPassDone)
            Text('Looking closer · ${_photosLeft(people.left)}', style: text.bodySmall?.copyWith(color: muted))
          else
            Text('Finding faces · ${_photosLeft(people.left)}', style: text.bodyMedium),
          if (analysis?.waiting case final wait?)
            Text(stageWaitText(wait), style: text.bodySmall?.copyWith(color: muted)),
        ],
      ),
    );
  }
}

/// "3,120 photos left".
String _photosLeft(int n) => n == 1 ? '1 photo left' : '${formatCount(n)} photos left';
