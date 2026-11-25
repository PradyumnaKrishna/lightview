// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../providers/people_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/state_view.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'faces.dart';
import 'naming.dart';
import 'people_text.dart';

/// Who's who?: the groups [whosWhoProvider] gives, one at a time, each
/// named or skipped; the page closes after the last.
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
    final groups = _groups ??= ref.watch(whosWhoProvider);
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
        _ => _card(groups[_at]),
      },
    );
  }

  Widget _card(Person group) => QuestionCard(
    header: PersonFace(face: group.cover, size: 104),
    caption: 'In ${photosText(group.photos)}',
    strip: FaceStrip(
      items: (ref.watch(personFacesProvider(group.id)).value ?? const <Face>[]).skip(1).take(5).toList(),
      face: (f) => f,
      size: 48,
      centered: true,
    ),
    question: _at == 0 ? 'Which one is you?' : 'Who is this?',
    answers: [
      NameField(controller: _name, named: ref.watch(namedPeopleProvider), errorText: _error, onSubmitted: _next),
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
  );

  /// Names the group asked about, then moves on; a refused name stays to be corrected.
  Future<void> _next() async {
    final name = _name.text.trim();
    if (name.isEmpty) return;
    setState(() => _naming = true);
    final outcome = await giveName(context, _groups![_at], name, close: false);
    if (!mounted) return;
    setState(() => _naming = false);
    switch (outcome) {
      // "Same person as …?" dismissed: still on this group.
      case null:
        return;
      case PersonBadName():
        setState(() => _error = badName);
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
