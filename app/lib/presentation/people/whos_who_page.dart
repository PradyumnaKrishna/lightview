// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/state_view.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'name_field.dart';
import 'people_actions.dart';
import 'people_text.dart';
import 'person_face.dart';

/// Who's who?: the largest groups nobody named, up to 15, biggest first,
/// one at a time: their face, a strip of their faces, "Which one is you?" for the first and
/// "Who is this?" after, and a name field suggesting the names already given. Next names the
/// group (a name someone has asks "Same person as Ravi?" first); Skip moves on. The page
/// closes after the last.
class WhosWhoPage extends ConsumerStatefulWidget {
  const WhosWhoPage({super.key});

  @override
  ConsumerState<WhosWhoPage> createState() => _WhosWhoPageState();
}

class _WhosWhoPageState extends ConsumerState<WhosWhoPage> {
  final _name = TextEditingController();

  /// The groups asked about, taken when the page opens: naming one changes People's order.
  List<Person>? _groups;
  int _at = 0;
  String? _error;
  bool _naming = false;

  @override
  void dispose() {
    _name.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final groups = _groups ??= switch (ref.watch(peopleProvider).value) {
      final everyone? => [
        for (final p in everyone)
          if (p.name == null && !p.hidden) p,
      ].take(15).toList(),
      null => null,
    };
    return Scaffold(
      appBar: AppBar(
        leading: const CloseButton(),
        title: const Text('Who\'s who?'),
        actions: [
          if (groups != null && _at < groups.length)
            Center(child: Text('${_at + 1} of ${groups.length}', style: context.textStyles.muted)),
          const SizedBox(width: Space.l),
        ],
      ),
      body: switch (groups) {
        null => const StateView.loading(),
        _ when _at >= groups.length => const StateView.empty(icon: Icons.people_outline, title: 'No one to name'),
        _ => _card(context, groups[_at]),
      },
    );
  }

  Widget _card(BuildContext context, Person group) {
    final text = Theme.of(context).textTheme;
    return Center(
      child: SingleChildScrollView(
        padding: const EdgeInsets.all(Space.l),
        child: Card(
          color: context.palette.surface,
          child: Padding(
            padding: const EdgeInsets.all(Space.xl),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              spacing: Space.l,
              children: [
                PersonFace(face: group.cover, size: 104),
                Text('In ${photosText(group.photos)}', style: context.textStyles.muted),
                _Strip(key: ValueKey(group.id), id: group.id),
                Text(_at == 0 ? 'Which one is you?' : 'Who is this?', style: text.titleLarge),
                NameField(controller: _name, named: namedPeople(ref), errorText: _error, onSubmitted: _next),
                Row(
                  spacing: Space.m,
                  children: [
                    Expanded(
                      child: AppButton(emphasis: ButtonEmphasis.secondary, onPressed: _advance, label: 'Skip'),
                    ),
                    Expanded(
                      child: ListenableBuilder(
                        listenable: _name,
                        builder: (context, _) =>
                            AppButton(onPressed: _naming || _name.text.trim().isEmpty ? null : _next, label: 'Next'),
                      ),
                    ),
                  ],
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }

  /// Names the group asked about, then moves on; a refused name stays to be corrected.
  Future<void> _next() async {
    final name = _name.text.trim();
    if (name.isEmpty) return;
    setState(() => _naming = true);
    final outcome = await giveName(context, ref, _groups![_at], name);
    if (!mounted) return;
    setState(() => _naming = false);
    switch (outcome) {
      // "Same person as …?" dismissed: still on this group.
      case null:
        return;
      case PersonBadName():
        setState(() => _error = 'Names are 1 to 100 characters');
      // Named, merged, or gone with regrouping meanwhile: on to the next either way.
      case PersonDone() || PersonNotFound():
        _advance();
    }
  }

  void _advance() {
    if (_at + 1 >= _groups!.length) {
      context.pop();
      return;
    }
    _name.clear();
    setState(() {
      _error = null;
      _at++;
    });
  }
}

/// A few of group [id]'s faces, clearest first.
class _Strip extends ConsumerStatefulWidget {
  const _Strip({super.key, required this.id});

  final String id;

  @override
  ConsumerState<_Strip> createState() => _StripState();
}

class _StripState extends ConsumerState<_Strip> {
  late final _faces = ref.read(peopleClientProvider).personFaces(widget.id);

  @override
  Widget build(BuildContext context) => FutureBuilder(
    future: _faces,
    builder: (context, snapshot) => SizedBox(
      height: 48,
      child: Row(
        mainAxisAlignment: MainAxisAlignment.center,
        spacing: Space.s,
        children: [for (final f in (snapshot.data ?? const <Face>[]).skip(1).take(5)) PersonFace(face: f, size: 48)],
      ),
    ),
  );
}
