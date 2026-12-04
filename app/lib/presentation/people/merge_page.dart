// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../l10n/l10n.dart';
import '../../providers/people_providers.dart';
import '../../ui/components/state_view.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'faces.dart';
import 'people_actions.dart';
import 'people_gate.dart';
import 'people_text.dart';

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
    final target = into == null ? null : ref.watch(personProvider(into));
    final first = _picked.isEmpty ? null : ref.watch(personProvider(_picked.first));
    final ready = !_merging && (into == null ? _picked.length >= 2 : _picked.isNotEmpty);
    return Scaffold(
      appBar: AppBar(
        leading: const CloseButton(),
        title: Text(switch (into) {
          null => context.l10n.peopleMergePeople,
          _ => context.l10n.peopleMergeWith(called(context.l10n, target)),
        }),
        actions: [
          TextButton(onPressed: ready ? _merge : null, child: Text(context.l10n.peopleMerge)),
          const SizedBox(width: Space.s),
        ],
      ),
      body: PeopleGate(
        builder: (context, _) {
          final others = [
            for (final p in ref.watch(visiblePeopleProvider) ?? const <Person>[])
              if (p.id != target?.id) p,
          ];
          if (others.isEmpty) return StateView.empty(icon: Icons.people_outline, title: context.l10n.peopleNoOneElse);
          return CustomScrollView(
            slivers: [
              SliverToBoxAdapter(
                child: Padding(
                  padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, 0),
                  child: Text(switch (first) {
                    _ when _picked.isEmpty =>
                      into == null ? context.l10n.peoplePickToMerge : context.l10n.peoplePickUpTo(_most),
                    final first? when into == null => context.l10n.peoplePickedInto(
                      _picked.length,
                      called(context.l10n, first),
                    ),
                    _ => context.l10n.peoplePicked(_picked.length),
                  }, style: context.textStyles.muted),
                ),
              ),
              FaceGrid(
                items: others,
                face: (p) => p.cover,
                caption: (p) => p.name,
                label: context.l10n.peopleNotNamedYet,
                mark: (p) => _picked.contains(p.id) ? FaceMark.picked : FaceMark.none,
                onTap: _toggle,
              ),
            ],
          );
        },
      ),
    );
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
    setState(() => _merging = true);
    final outcome = await mergePeople(context, ref, into: into, others: others);
    if (!mounted) return;
    setState(() => _merging = false);
    if (outcome is PersonDone) context.pop();
  }
}
