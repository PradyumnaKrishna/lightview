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
import 'naming.dart';
import 'people_actions.dart';
import 'people_text.dart';
import 'review_history.dart';

/// Review, "Are these Asha?": what may be person [id], one question at
/// a time.
class ReviewPage extends ConsumerStatefulWidget {
  const ReviewPage({super.key, required this.id});

  final String id;

  @override
  ConsumerState<ReviewPage> createState() => _ReviewPageState();
}

class _ReviewPageState extends ConsumerState<ReviewPage> {
  /// The person's ID now: a group's changes with the first answer.
  String get _id => ref.read(personMovesProvider)[widget.id] ?? widget.id;

  /// What was suggested when the page opened; an answer taken back is asked again next.
  List<Suggestion>? _queue;

  int _at = 0;

  /// While Some of them is open: the keys of the faces tapped as not the person.
  Set<String>? _excluded;
  bool _answering = false;

  @override
  Widget build(BuildContext context) {
    final person = ref.watch(personProvider(widget.id));
    final suggestions = ref.watch(suggestionsProvider(widget.id));
    final queue = _queue ??= suggestions.value?.toList();
    final name = person?.name;
    final excluded = _excluded;
    final history = ref.watch(reviewHistoryProvider)[person?.id] ?? const <ReviewAnswer>[];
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
          title: Text(switch ((excluded, name)) {
            (null, final name?) => 'Review $name',
            (null, null) => 'Review',
            _ => 'Not ${called(person)}?',
          }),
          actions: [
            if (excluded != null)
              TextButton(onPressed: _answering ? null : _someOfThem, child: const Text('Done'))
            else ...[
              if (queue != null && _at < queue.length)
                Center(child: Text('${_at + 1} of ${queue.length}', style: context.textStyles.muted)),
              IconButton(
                icon: const Icon(Icons.history),
                tooltip: 'History',
                onPressed: history.isEmpty ? null : () => showReviewHistory(context, person!.id, _undo),
              ),
            ],
            const SizedBox(width: Space.s),
          ],
        ),
        body: AsyncBody(
          values: [suggestions],
          errorTitle: loadFailed,
          retryLabel: tryAgain,
          onRetry: () => ref.invalidate(suggestionsProvider(widget.id)),
          builder: (context) => switch ((queue!, person)) {
            (final queue, _) when _at >= queue.length => const StateView.empty(
              icon: Icons.check_circle_outline,
              title: 'Nothing more to review',
            ),
            (_, null) => const StateView.loading(),
            (final queue, final person?) =>
              excluded == null
                  ? _group(context, person, queue[_at])
                  : _notThem(context, called(person), queue[_at].faces, excluded),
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
                    : () => group.person ? _samePerson(person, other) : _answer(yes: group.faces, no: const []),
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
        mark: (f) => excluded.contains(f.key) ? FaceMark.excluded : FaceMark.none,
        onTap: (f) => setState(() => excluded.contains(f.key) ? excluded.remove(f.key) : excluded.add(f.key)),
      ),
    ],
  );

  Future<void> _someOfThem() {
    final excluded = _excluded!;
    final faces = _queue![_at].faces;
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

  Future<void> _answer({required List<Face> yes, required List<Face> no}) => _record(
    () => ref.read(peopleClientProvider).answer(_id, yes: yes, no: no),
    yes: yes.length,
    no: no.length,
  );

  /// Yes to "Same person as Ravi?": merges [other] into [person], with the name the user
  /// keeps when both have one.
  Future<void> _samePerson(Person person, Person? other) async {
    final name = await nameToKeep(context, [person, ?other]);
    if (name == null || !mounted) return;
    final suggestion = _queue![_at];
    return _record(
      () => ref.read(peopleClientProvider).merge(_id, [suggestion.group], name: name),
      yes: suggestion.faces.length,
      no: 0,
    );
  }

  /// Makes [change], the answer to the question asked now, and keeps it in History.
  Future<void> _record(Future<PersonOutcome> Function() change, {required int yes, required int no}) async {
    setState(() => _answering = true);
    final suggestion = _queue![_at];
    final suggested = suggestion.person ? ref.read(personProvider(suggestion.group))?.name : null;
    final outcome = await changePerson(context, change(), person: _id);
    if (!mounted) return;
    setState(() {
      _answering = false;
      if (outcome case PersonDone(:final id, :final undo)) {
        ref.read(reviewHistoryProvider.notifier).add(id, (
          suggestion: suggestion,
          yes: yes,
          no: no,
          undo: undo,
          name: suggested,
          undone: false,
        ));
        _excluded = null;
        _at++;
      }
    });
  }

  /// Takes [answer] back, and asks about it again next.
  Future<void> _undo(ReviewAnswer answer) async {
    await ref.read(peopleClientProvider).undo(answer.undo!);
    if (!mounted) return;
    ref.read(reviewHistoryProvider.notifier).undone(answer.undo!);
    setState(() => _queue!.insert(_at, answer.suggestion));
  }
}
