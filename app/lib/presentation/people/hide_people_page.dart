// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'people_gate.dart';
import 'people_grid.dart';
import 'people_text.dart';

/// Hide people: everyone, named first, then groups, hidden ones dimmed
/// under a crossed-out eye. A tap dims or brightens a face; Done saves each change as a hide
/// or a show, and ✕ leaves without saving. A hidden person leaves People, Search and the
/// Library tile; their photos stay everywhere else.
class HidePeoplePage extends ConsumerStatefulWidget {
  const HidePeoplePage({super.key});

  @override
  ConsumerState<HidePeoplePage> createState() => _HidePeoplePageState();
}

class _HidePeoplePageState extends ConsumerState<HidePeoplePage> {
  /// The people tapped, whose hidden state Done turns over.
  final _flipped = <String>{};
  bool _saving = false;

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(
      leading: const CloseButton(),
      title: const Text('Hide people'),
      actions: [
        TextButton(onPressed: _saving ? null : _save, child: const Text('Done')),
        const SizedBox(width: Space.s),
      ],
    ),
    body: PeopleGate(
      builder: (context, everyone) {
        if (everyone.isEmpty) return const StateView.empty(icon: Icons.people_outline, title: 'No people yet');
        final dimmed = {
          for (final p in everyone)
            if (p.hidden != _flipped.contains(p.id)) p.id,
        };
        return CustomScrollView(
          slivers: [
            SliverToBoxAdapter(
              child: Padding(
                padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, 0),
                child: Text('Tap the people you don\'t want to see', style: context.textStyles.muted),
              ),
            ),
            PeopleGrid(
              people: everyone,
              captions: true,
              dimmed: dimmed,
              onTap: (p) => setState(() => _flipped.contains(p.id) ? _flipped.remove(p.id) : _flipped.add(p.id)),
            ),
            SliverPadding(padding: EdgeInsets.only(bottom: MediaQuery.paddingOf(context).bottom + Space.l)),
          ],
        );
      },
    ),
  );

  Future<void> _save() async {
    setState(() => _saving = true);
    final people = ref.read(peopleClientProvider);
    final everyone = {for (final p in ref.read(peopleProvider).value ?? const <Person>[]) p.id: p};
    var missed = false;
    for (final id in _flipped) {
      // Someone regrouping took away meanwhile has nothing to hide.
      final p = everyone[id];
      if (p == null || await people.setHidden(id, !p.hidden) is! PersonDone) missed = true;
    }
    if (!mounted) return;
    if (missed) showToast(context, personNotFound, kind: ToastKind.error);
    context.pop();
  }
}
