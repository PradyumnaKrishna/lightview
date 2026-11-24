// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../domain/models/people.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'people_text.dart';
import 'person_face.dart';

/// An answer given in Review this visit: the group asked about, how many of its faces were
/// said to be the person's ([yes]) and not ([no]), and what takes it back ([undo], null when
/// the engine gave nothing to undo with). [undone] once History took it back.
class ReviewAnswer {
  ReviewAnswer({required this.suggestion, required this.yes, required this.no, required this.undo});

  final Suggestion suggestion;
  final int yes;
  final int no;
  final int? undo;
  bool undone = false;
}

/// Review's History: this visit's [answers], latest first, each with Undo, which calls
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
                subtitle: Text(
                  a.yes > 0 && a.no > 0 ? '${a.yes} of ${a.yes + a.no} faces' : photosText(_photos(a.suggestion)),
                  style: context.textStyles.muted,
                ),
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
