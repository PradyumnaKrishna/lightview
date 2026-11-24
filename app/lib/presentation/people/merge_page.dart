// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/state_view.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'people_actions.dart';
import 'people_gate.dart';
import 'people_grid.dart';
import 'people_text.dart';

/// Merging: "Merge Asha with…", every other person in People's grid,
/// up to five picked; Merge moves their faces, and a name, to [into], with a "Merged" toast
/// and Undo; when they carry different names, it asks first which to keep. Without [into] (People › ⋮ › Merge people) the first picked is the one
/// the others go into, and up to six are picked. Pops [into]'s ID after merging, which
/// changes when [into] was a group.
class MergePage extends ConsumerStatefulWidget {
  const MergePage({super.key, this.into});

  final String? into;

  @override
  ConsumerState<MergePage> createState() => _MergePageState();
}

class _MergePageState extends ConsumerState<MergePage> {
  final _picked = <String>[];
  bool _merging = false;

  static const _most = 5;

  @override
  Widget build(BuildContext context) {
    final into = widget.into;
    final people = ref.watch(peopleProvider).value ?? const <Person>[];
    final target = into == null ? null : people.where((p) => p.id == into).firstOrNull;
    final ready = !_merging && (into == null ? _picked.length >= 2 : _picked.isNotEmpty);
    return Scaffold(
      appBar: AppBar(
        leading: const CloseButton(),
        title: Text(switch (into) {
          null => 'Merge people',
          _ => 'Merge ${target?.name ?? 'this person'} with…',
        }),
        actions: [
          TextButton(onPressed: ready ? _merge : null, child: const Text('Merge')),
          const SizedBox(width: Space.s),
        ],
      ),
      body: PeopleGate(
        builder: (context, everyone) {
          final others = [
            for (final p in everyone)
              if (!p.hidden && p.id != into) p,
          ];
          if (others.isEmpty) return const StateView.empty(icon: Icons.people_outline, title: 'No one else yet');
          return CustomScrollView(
            slivers: [
              SliverToBoxAdapter(
                child: Padding(
                  padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, 0),
                  child: Text(_line(everyone), style: context.textStyles.muted),
                ),
              ),
              PeopleGrid(people: others, captions: true, selected: _picked.toSet(), onTap: _toggle),
            ],
          );
        },
      ),
    );
  }

  /// "2 picked", or, picking from People, who they go into.
  String _line(List<Person> everyone) {
    if (_picked.isEmpty) return widget.into == null ? 'Pick the people who are one person' : 'Pick up to $_most';
    final first = everyone.where((p) => p.id == _picked.first).firstOrNull;
    return widget.into == null && first != null
        ? '${_picked.length} picked · into ${personName(first)}'
        : '${_picked.length} picked';
  }

  void _toggle(Person p) => setState(() {
    if (!_picked.remove(p.id) && _picked.length < _most + (widget.into == null ? 1 : 0)) _picked.add(p.id);
  });

  Future<void> _merge() async {
    final into = widget.into ?? _picked.first;
    final others = [
      for (final id in _picked)
        if (id != into) id,
    ];
    final everyone = ref.read(peopleProvider).value ?? const <Person>[];
    final name = await nameToKeep(context, [
      for (final id in [into, ...others]) ?everyone.where((p) => p.id == id).firstOrNull,
    ]);
    if (name == null || !mounted) return;
    setState(() => _merging = true);
    final outcome = await mergePeople(context, ref, into: into, others: others, name: name);
    if (!mounted) return;
    setState(() => _merging = false);
    if (outcome is PersonDone) context.pop(outcome.id);
  }
}
