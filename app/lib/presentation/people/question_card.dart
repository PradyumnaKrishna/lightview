// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';

/// A question about someone, as Review asks it: [header] (who it is about),
/// [caption], a [strip] of faces, the [question], then the [answers].
class QuestionCard extends StatelessWidget {
  const QuestionCard({
    super.key,
    required this.header,
    required this.caption,
    required this.strip,
    required this.question,
    required this.answers,
  });

  final Widget header;
  final String caption;
  final Widget strip;
  final String question;
  final List<Widget> answers;

  @override
  Widget build(BuildContext context) => Center(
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
              header,
              Text(caption, style: context.textStyles.muted),
              strip,
              Padding(
                padding: const EdgeInsets.symmetric(horizontal: Space.xl),
                child: Text(question, style: Theme.of(context).textTheme.titleLarge, textAlign: TextAlign.center),
              ),
              for (final answer in answers)
                Padding(
                  padding: const EdgeInsets.symmetric(horizontal: Space.xl),
                  child: answer,
                ),
            ],
          ),
        ),
      ),
    ),
  );
}
