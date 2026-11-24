// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../domain/models/people.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'people_text.dart';
import 'person_face.dart';

/// An answer given in Review: the [suggestion] asked about, how many of its faces were
/// said to be the person's ([yes]) and not ([no]), and what takes it back ([undo], null when
/// the engine gave nothing to undo with). [name] is the suggested person's when
/// [suggestion] is a person ("Same person as Ravi?"), as it was then. [undone] once History
/// took it back.
class ReviewAnswer {
  ReviewAnswer({required this.suggestion, required this.yes, required this.no, required this.undo, this.name});

  final Suggestion suggestion;
  final int yes;
  final int no;
  final int? undo;
  final String? name;
  bool undone = false;
}

/// Review's answers this app session, by the person reviewed, oldest first: History lists
/// them on every visit to Review until the app closes.
final reviewHistoryProvider = NotifierProvider<ReviewHistory, Map<String, List<ReviewAnswer>>>(ReviewHistory.new);

class ReviewHistory extends Notifier<Map<String, List<ReviewAnswer>>> {
  @override
  Map<String, List<ReviewAnswer>> build() => const {};

  /// Adds [answer] about person [from], who is [to] now (a group becomes a person with its
  /// first answer), and moves their earlier answers to [to].
  void add(String from, String to, ReviewAnswer answer) => state = {
    for (final MapEntry(:key, :value) in state.entries)
      if (key != from && key != to) key: value,
    to: [...?state[from], if (from != to) ...?state[to], answer],
  };
}

/// Review's History: [answers], latest first, each with Undo, which calls
/// [onUndo] and then shows "Undone" in its place.
Future<void> showReviewHistory(
  BuildContext context,
  List<ReviewAnswer> answers,
  Future<void> Function(ReviewAnswer answer) onUndo,
) => showDialog<void>(
  context: context,
  builder: (context) => StatefulBuilder(
    builder: (context, setDialog) => AlertDialog(
      title: const Text('History'),
      contentPadding: const EdgeInsets.symmetric(vertical: Space.l),
      content: SizedBox(
        width: double.maxFinite,
        child: ListView(
          shrinkWrap: true,
          children: [
            for (final a in answers.reversed)
              ListTile(
                contentPadding: const EdgeInsets.symmetric(horizontal: Space.xl),
                // The face most like the person: the strip's last.
                leading: PersonFace(face: a.suggestion.faces.last, size: 40),
                title: Text(switch (a) {
                  ReviewAnswer(no: 0) => 'Yes',
                  ReviewAnswer(yes: 0) => 'No',
                  _ => 'Some of them',
                }),
                subtitle: Text(switch (a) {
                  ReviewAnswer(name: final name?) when a.suggestion.person => 'Same person as $name?',
                  _ when a.suggestion.person => 'Same person?',
                  ReviewAnswer(yes: > 0, no: > 0) => '${a.yes} of ${a.yes + a.no} faces',
                  _ => photosText(_photos(a.suggestion)),
                }, style: context.textStyles.muted),
                trailing: a.undone
                    ? Text('Undone', style: context.textStyles.muted)
                    : TextButton(
                        onPressed: a.undo == null
                            ? null
                            : () async {
                                await onUndo(a);
                                setDialog(() {});
                              },
                        child: const Text('Undo'),
                      ),
              ),
          ],
        ),
      ),
      actions: [
        TextButton(
          onPressed: () => Navigator.pop(context),
          child: Text(MaterialLocalizations.of(context).closeButtonLabel),
        ),
      ],
    ),
  ),
);

/// The photos [s]'s faces are in.
int _photos(Suggestion s) => {for (final f in s.faces) f.itemId}.length;
