// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../providers/engine_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../common_text.dart';
import 'not_them_grid.dart';
import 'people_text.dart';
import 'person_face.dart';
import 'review_history.dart';

/// Review, "Are these Asha?": the groups that look like person [id],
/// most alike first, one at a time as a strip of faces, least alike first so a mistake
/// shows. Yes makes the whole group theirs; No refuses it for good; Some of them turns the
/// strip into a grid where the faces that aren't them are tapped, and Done makes the rest
/// theirs. Skip leaves a group for another time. History lists this visit's answers, each
/// with Undo. Pops the person's ID (new when a group became a person).
class ReviewPage extends ConsumerStatefulWidget {
  const ReviewPage({super.key, required this.id});

  final String id;

  @override
  ConsumerState<ReviewPage> createState() => _ReviewPageState();
}

class _ReviewPageState extends ConsumerState<ReviewPage> {
  /// The person's ID now: a group's changes with the first answer.
  late String _id = widget.id;

  /// The groups to ask about; an answer taken back is asked again next.
  final _queue = <Suggestion>[];
  late Future<void> _loaded = _load();

  /// The group asked about now, an index into [_queue].
  int _at = 0;

  /// While Some of them is open: the keys of the faces tapped as not the person.
  Set<String>? _excluded;
  final _history = <ReviewAnswer>[];
  bool _answering = false;

  Future<void> _load() async => _queue
    ..clear()
    ..addAll(await ref.read(peopleClientProvider).suggestions(_id));

  @override
  Widget build(BuildContext context) {
    final person = ref.watch(peopleProvider.select((v) => v.value?.where((p) => p.id == _id).firstOrNull));
    final name = person?.name;
    final excluded = _excluded;
    return PopScope(
      // Back leaves Some of them first.
      canPop: excluded == null,
      onPopInvokedWithResult: (popped, _) {
        if (!popped) setState(() => _excluded = null);
      },
      child: Scaffold(
        appBar: AppBar(
          leading: excluded == null
              ? CloseButton(onPressed: () => context.pop(_id))
              : BackButton(onPressed: () => setState(() => _excluded = null)),
          title: Text(switch ((excluded, name)) {
            (null, final name?) => 'Review $name',
            (null, null) => 'Review',
            (_, final name?) => 'Not $name?',
            (_, null) => 'Not them?',
          }),
          actions: [
            if (excluded != null)
              TextButton(onPressed: _answering ? null : _someOfThem, child: const Text('Done'))
            else ...[
              if (_at < _queue.length)
                Center(child: Text('${_at + 1} of ${_queue.length}', style: context.textStyles.muted)),
              IconButton(
                icon: const Icon(Icons.history),
                tooltip: 'History',
                onPressed: _history.isEmpty ? null : () => showReviewHistory(context, _history, _undo),
              ),
            ],
            const SizedBox(width: Space.s),
          ],
        ),
        body: FutureBuilder(
          future: _loaded,
          builder: (context, snapshot) => switch (snapshot) {
            AsyncSnapshot(connectionState: ConnectionState.done, hasError: false) when _at >= _queue.length =>
              const StateView.empty(icon: Icons.check_circle_outline, title: 'Nothing more to review'),
            AsyncSnapshot(connectionState: ConnectionState.done, hasError: false) when person != null =>
              excluded == null
                  ? _group(context, person, _queue[_at])
                  : NotThemGrid(
                      name: name ?? 'them',
                      faces: _queue[_at].faces,
                      excluded: excluded,
                      onTap: (f) =>
                          setState(() => excluded.contains(f.key) ? excluded.remove(f.key) : excluded.add(f.key)),
                    ),
            AsyncSnapshot(hasError: true) => StateView.error(
              title: loadFailed,
              action: AppButton(onPressed: () => setState(() => _loaded = _load()), label: tryAgain),
            ),
            _ => const StateView.loading(),
          },
        ),
      ),
    );
  }

  /// The group as a card: the person, its strip of faces, and the answers.
  Widget _group(BuildContext context, Person person, Suggestion group) {
    final text = Theme.of(context).textTheme;
    final name = person.name;
    final photos = {for (final f in group.faces) f.itemId}.length;
    return Center(
      child: SingleChildScrollView(
        padding: const EdgeInsets.all(Space.l),
        child: Card(
          color: context.palette.surface,
          child: Padding(
            padding: const EdgeInsets.symmetric(vertical: Space.xl),
            child: Column(
              mainAxisSize: MainAxisSize.min,
              spacing: Space.l,
              children: [
                Row(
                  mainAxisAlignment: MainAxisAlignment.center,
                  spacing: Space.m,
                  children: [
                    PersonFace(face: person.cover, size: 56),
                    Text(personName(person), style: text.titleMedium),
                  ],
                ),
                Text('A group of ${photosText(photos)}', style: context.textStyles.muted),
                SizedBox(
                  height: 64,
                  child: ListView.separated(
                    scrollDirection: Axis.horizontal,
                    padding: const EdgeInsets.symmetric(horizontal: Space.xl),
                    itemCount: group.faces.length,
                    separatorBuilder: (_, _) => const SizedBox(width: Space.s),
                    itemBuilder: (_, i) => PersonFace(face: group.faces[i], size: 64),
                  ),
                ),
                Text(
                  name == null ? 'Are these the same person?' : 'Are these $name?',
                  style: text.titleLarge,
                  textAlign: TextAlign.center,
                ),
                Padding(
                  padding: const EdgeInsets.symmetric(horizontal: Space.xl),
                  child: Row(
                    spacing: Space.m,
                    children: [
                      Expanded(
                        child: AppButton(
                          emphasis: ButtonEmphasis.secondary,
                          onPressed: _answering ? null : () => _answer(yes: const [], no: group.faces),
                          label: 'No',
                        ),
                      ),
                      Expanded(
                        child: AppButton(
                          onPressed: _answering ? null : () => _answer(yes: group.faces, no: const []),
                          label: 'Yes',
                        ),
                      ),
                    ],
                  ),
                ),
                Wrap(
                  alignment: WrapAlignment.center,
                  spacing: Space.s,
                  children: [
                    AppButton(
                      emphasis: ButtonEmphasis.plain,
                      onPressed: _answering ? null : () => setState(() => _excluded = {}),
                      label: 'Some of them',
                    ),
                    AppButton(emphasis: ButtonEmphasis.plain, onPressed: () => setState(() => _at++), label: 'Skip'),
                  ],
                ),
              ],
            ),
          ),
        ),
      ),
    );
  }

  Future<void> _someOfThem() {
    final excluded = _excluded!;
    final faces = _queue[_at].faces;
    return _answer(
      yes: [
        for (final f in faces)
          if (!excluded.contains(f.key)) f,
      ],
      no: [
        for (final f in faces)
          if (excluded.contains(f.key)) f,
      ],
    );
  }

  Future<void> _answer({required List<Face> yes, required List<Face> no}) async {
    setState(() => _answering = true);
    final group = _queue[_at];
    final outcome = await ref.read(peopleClientProvider).answer(_id, yes: yes, no: no);
    if (!mounted) return;
    setState(() {
      _answering = false;
      if (outcome case PersonDone(:final id, :final undo)) {
        _id = id;
        _history.add(ReviewAnswer(suggestion: group, yes: yes.length, no: no.length, undo: undo));
        _excluded = null;
        _at++;
      }
    });
    if (outcome is! PersonDone) {
      showToast(context, personNotFound, kind: ToastKind.error);
      context.pop();
    }
  }

  /// Takes [answer] back, and asks about its group again next.
  Future<void> _undo(ReviewAnswer answer) async {
    await ref.read(peopleClientProvider).undo(answer.undo!);
    if (!mounted) return;
    setState(() {
      answer.undone = true;
      _queue.insert(_at, answer.suggestion);
    });
  }
}
