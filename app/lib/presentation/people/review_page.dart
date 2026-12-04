// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:go_router/go_router.dart';

import '../../domain/models/people.dart';
import '../../l10n/l10n.dart';
import '../../providers/engine_providers.dart';
import '../../providers/people_providers.dart';
import '../../routing/routes.dart';
import '../../ui/components/app_button.dart';
import '../../ui/components/async_body.dart';
import '../../ui/components/state_view.dart';
import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'faces.dart';
import 'people_actions.dart';
import 'people_text.dart';

class ReviewPage extends ConsumerStatefulWidget {
  const ReviewPage({super.key, this.id});

  final String? id;

  @override
  ConsumerState<ReviewPage> createState() => _ReviewPageState();
}

class _ReviewPageState extends ConsumerState<ReviewPage> {
  List<Question>? _queue;

  int _at = 0;

  final _marked = <String>{};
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
    return PopScope(
      canPop: _marked.isEmpty,
      onPopInvokedWithResult: (popped, _) {
        if (!popped) setState(_marked.clear);
      },
      child: Scaffold(
        appBar: AppBar(
          leading: const CloseButton(),
          title: Text(switch ((id, name)) {
            (null, _) => context.l10n.peopleReviewAllTitle,
            (_, final name?) => context.l10n.peopleReviewName(name),
            (_, null) => context.l10n.peopleReviewTitle,
          }),
          actions: [
            if (queue != null && _at < queue.length)
              Center(
                child: Text(context.l10n.peopleQuestionOf(_at + 1, queue.length), style: context.textStyles.muted),
              ),
            const SizedBox(width: Space.s),
          ],
        ),
        body: AsyncBody(
          values: [asked],
          onRetry: () => id == null ? ref.invalidate(questionsProvider) : ref.invalidate(suggestionsProvider(id)),
          builder: (context) => switch ((question, person)) {
            (null, _) => StateView.empty(icon: Icons.check_circle_outline, title: context.l10n.peopleNothingToReview),
            (_, null) => const StateView.loading(),
            (final question?, final person?) => _group(context, person, question.suggestion),
          },
        ),
      ),
    );
  }

  Widget _group(BuildContext context, Person person, Suggestion group) {
    final name = person.name;
    final photos = {for (final f in group.faces) f.itemId}.length;
    final other = group.person ? ref.watch(personProvider(group.group)) : null;
    final l10n = context.l10n;
    return _QuestionCard(
      faces: [
        PersonFace(face: person.cover, size: 56),
        if (other case final other?) PersonFace(face: other.cover, size: 56),
      ],
      question: switch ((group.person, name, other?.name)) {
        (true, _, final other?) => l10n.peopleSamePersonAs(other),
        (true, _, null) => l10n.peopleSamePerson,
        (false, final name?, _) => l10n.peopleAreThese(name),
        (false, null, _) => l10n.peopleAreTheseSamePerson,
      },
      caption: group.person ? l10n.peopleAnotherPerson(other?.photos ?? photos) : l10n.peoplePhotos(photos),
      // A merge takes the whole person, so no face of theirs can be marked.
      hint: switch ((group.person, _marked.length)) {
        (true, _) => null,
        (false, 0) => l10n.peopleHoldToSelect(called(l10n, person)),
        (false, final n) => l10n.peopleMarkedNot(n, called(l10n, person)),
      },
      grid: FaceGrid<Face>(
        items: group.faces,
        face: (f) => f,
        maxSize: switch (group.faces.length) {
          <= 4 => 200,
          <= 9 => 140,
          _ => 100,
        },
        mark: (f) => _marked.contains(f.key) ? FaceMark.notThem : FaceMark.none,
        // The viewer goes over Review, so Back returns to this question as it was.
        onTap: _marked.isEmpty ? (f) => context.push(Routes.viewerOfItem(f.itemId)) : _toggle,
        onLongPress: group.person ? null : _toggle,
      ),
      answers: [
        AppButton(
          emphasis: ButtonEmphasis.secondary,
          onPressed: _answering ? null : () => _answer(group.faces, (_) => false),
          label: l10n.peopleNo,
        ),
        AppButton(
          onPressed: _answering
              ? null
              : () => group.person ? _merge(group.group) : _answer(group.faces, (f) => !_marked.contains(f.key)),
          label: _marked.isEmpty ? l10n.peopleYes : l10n.peopleYesToTheRest,
        ),
      ],
      onSkip: () => setState(() => _ask(_at + 1)),
    );
  }

  void _toggle(Face face) => setState(() {
    if (!_marked.remove(face.key)) _marked.add(face.key);
  });

  void _ask(int at) {
    _at = at;
    _marked.clear();
  }

  Future<void> _answer(List<Face> faces, bool Function(Face) theirs) {
    final yes = <Face>[], no = <Face>[];
    for (final f in faces) {
      (theirs(f) ? yes : no).add(f);
    }
    final id = _queue![_at].personId;
    return _record(
      () => ref.read(peopleClientProvider).answer(id, yes: yes, no: no),
      done: yes.isEmpty
          ? context.l10n.peopleNot(called(context.l10n, ref.read(personProvider(id))))
          : context.l10n.peopleAddedTo(called(context.l10n, ref.read(personProvider(id)))),
    );
  }

  Future<void> _merge(String other) {
    final id = _queue![_at].personId;
    return _record(
      () => ref.read(peopleClientProvider).merge(id, [other]),
      done: context.l10n.peopleMerged,
      merged: other,
    );
  }

  Future<void> _record(Future<PersonOutcome> Function() change, {required String done, String? merged}) async {
    setState(() => _answering = true);
    final asked = _at;
    final before = _queue!;
    final people = ref.read(peopleClientProvider);
    final outcome = await changePerson(
      context,
      change(),
      untilShown: false,
      done: done,
      undo: (outcome) => switch (outcome.undo) {
        final handle? => () async {
          await people.undo(handle);
          if (mounted) {
            ref.invalidate(questionCountProvider);
            setState(() {
              _queue = before;
              _ask(asked);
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
        _ask(_at + 1);
      }
    });
  }
}

class _QuestionCard extends StatelessWidget {
  const _QuestionCard({
    required this.faces,
    required this.question,
    required this.caption,
    this.hint,
    required this.grid,
    required this.answers,
    required this.onSkip,
  });

  final List<Widget> faces;
  final String question;
  final String caption;
  final String? hint;
  final Widget grid;
  final List<Widget> answers;
  final VoidCallback onSkip;

  @override
  Widget build(BuildContext context) {
    final hint = this.hint;
    final bottom = MediaQuery.paddingOf(context).bottom;
    final bar = 2 * Space.m + MediaQuery.textScalerOf(context).scale(minTouchTarget);
    return Column(
      children: [
        Expanded(
          child: CustomScrollView(
            slivers: [
              SliverPadding(
                padding: const EdgeInsets.symmetric(horizontal: Space.l, vertical: Space.s),
                sliver: SliverToBoxAdapter(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    spacing: Space.m,
                    children: [
                      Row(
                        spacing: Space.m,
                        children: [
                          ...faces,
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Text(question, style: Theme.of(context).textTheme.titleMedium),
                                Text(caption, style: context.textStyles.muted),
                              ],
                            ),
                          ),
                        ],
                      ),
                      if (hint != null) Text(hint, style: context.textStyles.muted),
                    ],
                  ),
                ),
              ),
              grid,
            ],
          ),
        ),
        ToastClearance(
          height: bar + bottom,
          child: DecoratedBox(
            decoration: BoxDecoration(
              color: context.palette.background,
              border: Border(top: BorderSide(color: context.palette.divider)),
            ),
            child: Padding(
              padding: EdgeInsets.fromLTRB(Space.l, Space.m, Space.l, Space.m + bottom),
              child: Center(
                child: ConstrainedBox(
                  constraints: const BoxConstraints(maxWidth: 600),
                  child: Row(
                    spacing: Space.s,
                    children: [
                      AppButton(emphasis: ButtonEmphasis.plain, onPressed: onSkip, label: context.l10n.peopleSkip),
                      for (final answer in answers) Expanded(child: answer),
                    ],
                  ),
                ),
              ),
            ),
          ),
        ),
      ],
    );
  }
}
