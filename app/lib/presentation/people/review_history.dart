// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../providers/people_providers.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';
import 'faces.dart';
import 'people_text.dart';

/// Review's History: person [id]'s answers, latest first, each with Undo, which calls
/// [onUndo]; one taken back reads "Undone".
Future<void> showReviewHistory(BuildContext context, String id, Future<void> Function(ReviewAnswer answer) onUndo) =>
    showDialog<void>(
      context: context,
      builder: (_) => _History(id: id, onUndo: onUndo),
    );

class _History extends ConsumerWidget {
  const _History({required this.id, required this.onUndo});

  final String id;
  final Future<void> Function(ReviewAnswer answer) onUndo;

  @override
  Widget build(BuildContext context, WidgetRef ref) {
    final answers = ref.watch(reviewHistoryProvider)[id] ?? const <ReviewAnswer>[];
    return AlertDialog(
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
                title: Text(
                  a.no == 0
                      ? 'Yes'
                      : a.yes == 0
                      ? 'No'
                      : 'Some of them',
                ),
                subtitle: Text(switch (a) {
                  _ when a.suggestion.person => a.name == null ? 'Same person?' : 'Same person as ${a.name}?',
                  _ when a.yes > 0 && a.no > 0 => '${a.yes} of ${a.yes + a.no} faces',
                  _ => photosText({for (final f in a.suggestion.faces) f.itemId}.length),
                }, style: context.textStyles.muted),
                trailing: a.undone
                    ? Text('Undone', style: context.textStyles.muted)
                    : TextButton(onPressed: a.undo == null ? null : () => onUndo(a), child: const Text('Undo')),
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
    );
  }
}
