// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/people.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/state_view.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import '../common_text.dart';
import 'faces.dart';
import 'people_actions.dart';
import 'people_text.dart';
import 'question_card.dart';

class ReviewPage extends ConsumerStatefulWidget {
  const ReviewPage({super.key, this.id});

  final String? id;

  @override
  ConsumerState<ReviewPage> createState() => _ReviewPageState();
}

class _ReviewPageState extends ConsumerState<ReviewPage> {
  /// The ID of the person [question] is about now: a group's changes with the first answer.
  String _idOf(Question question) => ref.read(personMovesProvider)[question.personId] ?? question.personId;

  /// What was asked when the page opened.
  List<Question>? _queue;

  int _at = 0;

  /// While Some of them is open: the keys of the faces tapped as not the person.
  Set<String>? _excluded;
  bool _answering = false;

  @override
  Widget build(BuildContext context) {
    final id = widget.id;
    final asked = id == null
        ? ref.watch(questionsProvider)
        : ref.watch(suggestionsProvider(id)).whenData((all) => [for (final s in all) (personId: id, suggestion: s)]);
    final queue = _queue ??= asked.value?.toList();
    final question = queue != null && _at < queue.length ? queue[_at] : null;
    final person = question == null ? null : ref.watch(personProvider(question.personId));
    final name = id == null ? null : ref.watch(personProvider(id))?.name;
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
              ? const CloseButton()
              : BackButton(onPressed: () => setState(() => _excluded = null)),
          title: Text(switch ((excluded, id, name)) {
            (null, null, _) => 'Review all',
            (null, _, final name?) => 'Review $name',
            (null, _, null) => 'Review',
            _ => 'Not ${called(person)}?',
          }),
          actions: [
            if (excluded != null)
              TextButton(onPressed: _answering ? null : _someOfThem, child: const Text('Done'))
            else if (queue != null && _at < queue.length)
              Center(child: Text('${_at + 1} of ${queue.length}', style: context.textStyles.muted)),
            const SizedBox(width: Space.s),
          ],
        ),
        body: AsyncBody(
          values: [asked],
          errorTitle: loadFailed,
          retryLabel: tryAgain,
          onRetry: () => id == null ? ref.invalidate(questionsProvider) : ref.invalidate(suggestionsProvider(id)),
          builder: (context) => switch ((question, person)) {
            (null, _) => const StateView.empty(icon: Icons.check_circle_outline, title: 'Nothing more to review'),
            (_, null) => const StateView.loading(),
            (final question?, final person?) =>
              excluded == null
                  ? _group(context, person, question.suggestion)
                  : _notThem(context, called(person), question.suggestion.faces, excluded),
          },
        ),
      ),
    );
  }

  /// The question: the person, the group's faces, and the answers.
  Widget _group(BuildContext context, Person person, Suggestion group) {
    final name = person.name;
    final photos = {for (final f in group.faces) f.itemId}.length;
    final other = group.person ? ref.watch(personProvider(group.group)) : null;
    return QuestionCard(
      header: Row(
        mainAxisAlignment: MainAxisAlignment.center,
        spacing: Space.m,
        children: [
          PersonFace(face: person.cover, size: 56),
          Text(personName(person), style: Theme.of(context).textTheme.titleMedium),
        ],
      ),
      caption: group.person
          ? 'Another person, in ${photosText(other?.photos ?? photos)}'
          : 'A group of ${photosText(photos)}',
      strip: FaceStrip(
        items: group.faces,
        face: (f) => f,
        size: 64,
        padding: const EdgeInsets.symmetric(horizontal: Space.xl),
      ),
      question: switch ((group.person, name, other?.name)) {
        (true, _, final other?) => 'Same person as $other?',
        (true, _, null) => 'Same person?',
        (false, final name?, _) => 'Are these $name?',
        (false, null, _) => 'Are these the same person?',
      },
      answers: [
        Row(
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
                onPressed: _answering
                    ? null
                    : () => group.person ? _merge(group.group) : _answer(yes: group.faces, no: const []),
                label: 'Yes',
              ),
            ),
          ],
        ),
        Wrap(
          alignment: WrapAlignment.center,
          spacing: Space.s,
          children: [
            if (!group.person)
              AppButton(
                emphasis: ButtonEmphasis.plain,
                onPressed: _answering ? null : () => setState(() => _excluded = {}),
                label: 'Some of them',
              ),
            AppButton(emphasis: ButtonEmphasis.plain, onPressed: () => setState(() => _at++), label: 'Skip'),
          ],
        ),
      ],
    );
  }

  /// Some of them: the group's faces, the [excluded] ones tapped as not [name].
  Widget _notThem(BuildContext context, String name, List<Face> faces, Set<String> excluded) => CustomScrollView(
    slivers: [
      SliverPadding(
        padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, 0),
        sliver: SliverToBoxAdapter(
          child: Text(
            excluded.isEmpty
                ? 'Tap the ones that aren\'t $name'
                : 'Tap the ones that aren\'t $name · ${excluded.length} tapped',
            style: context.textStyles.muted,
          ),
        ),
      ),
      FaceGrid(
        items: faces,
        face: (f) => f,
        columns: 4,
        mark: (f) => excluded.contains(f.key) ? FaceMark.off : FaceMark.none,
        onTap: (f) => setState(() => excluded.contains(f.key) ? excluded.remove(f.key) : excluded.add(f.key)),
      ),
    ],
  );

  Future<void> _someOfThem() {
    final excluded = _excluded!;
    final faces = _queue![_at].suggestion.faces;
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

  Future<void> _answer({required List<Face> yes, required List<Face> no}) {
    final id = _idOf(_queue![_at]);
    return _record(
      () => ref.read(peopleClientProvider).answer(id, yes: yes, no: no),
      done: yes.isEmpty
          ? 'Not ${called(ref.read(personProvider(id)))}'
          : 'Added to ${called(ref.read(personProvider(id)))}',
    );
  }

  Future<void> _merge(String other) {
    final id = _idOf(_queue![_at]);
    return _record(() => ref.read(peopleClientProvider).merge(id, [other]), done: 'Merged', merged: other);
  }

  /// Makes [change], the answer to the question asked now, and says [done] with Undo, which
  /// takes the answer back and asks the question again.
  Future<void> _record(Future<PersonOutcome> Function() change, {required String done, String? merged}) async {
    setState(() => _answering = true);
    final asked = _at;
    final before = _queue!;
    final id = _idOf(before[asked]);
    final people = ref.read(peopleClientProvider);
    final outcome = await changePerson(
      context,
      change(),
      person: id,
      done: done,
      undo: (outcome) => switch (outcome.undo) {
        final handle? => () async {
          await people.undo(handle);
          if (mounted) {
            ref.invalidate(questionCountProvider);
            setState(() {
              _queue = before;
              _at = asked;
            });
          }
        },
        null => null,
      },
    );
    if (!mounted) return;
    setState(() {
      _answering = false;
      if (outcome is PersonDone) {
        if (merged != null) {
          _queue = [
            ...before.take(asked + 1),
            for (final q in before.skip(asked + 1))
              if (q.personId != merged && !(q.suggestion.person && q.suggestion.group == merged)) q,
          ];
        }
        ref.invalidate(questionCountProvider);
        _excluded = null;
        _at++;
      }
    });
  }
}
