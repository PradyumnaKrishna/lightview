// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'faces.dart';
import 'people_gate.dart';
import 'people_text.dart';

class HidePeoplePage extends ConsumerStatefulWidget {
  const HidePeoplePage({super.key});

  @override
  ConsumerState<HidePeoplePage> createState() => _HidePeoplePageState();
}

class _HidePeoplePageState extends ConsumerState<HidePeoplePage> {
  /// Kept while Done saves, so a person doesn't flash back before People sends the change.
  final _hide = <String, bool>{};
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
        return CustomScrollView(
          slivers: [
            SliverToBoxAdapter(
              child: Padding(
                padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, 0),
                child: Text('Tap the people you don\'t want to see', style: context.textStyles.muted),
              ),
            ),
            FaceGrid(
              items: everyone,
              face: (p) => p.cover,
              caption: (p) => p.name,
              label: notNamedYet,
              mark: (p) => (_hide[p.id] ?? p.hidden) ? FaceMark.off : FaceMark.none,
              onTap: (p) => setState(() => _hide[p.id] = !(_hide[p.id] ?? p.hidden)),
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
    final everyone = {for (final p in ref.read(peopleProvider).value?.people ?? const <Person>[]) p.id: p};
    var missed = false;
    PersonDone? last;
    for (final MapEntry(key: id, value: hide) in _hide.entries) {
      // Someone regrouping took away meanwhile has nothing to hide.
      final person = everyone[id];
      if (person?.hidden == hide) continue;
      switch (person == null ? const PersonNotFound() : await people.setHidden(id, hide)) {
        case final PersonDone done:
          last = done;
        case _:
          missed = true;
      }
    }
    if (last != null && mounted) await peopleShowing(ProviderScope.containerOf(context, listen: false), last);
    if (!mounted) return;
    if (missed) showToast(context, personNotFound, kind: ToastKind.error);
    context.pop();
  }
}
