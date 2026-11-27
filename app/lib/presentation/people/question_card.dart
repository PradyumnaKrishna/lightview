// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../ui/components/app_button.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';
import '../../ui/typography.dart';

/// A question about someone, as Review asks it: the [faces] it is about beside the
/// [question] and its [caption], a [strip] of faces, the [answers] in one row, and Skip.
/// It sits at the top, so a toast at the bottom never covers it.
class QuestionCard extends StatelessWidget {
  const QuestionCard({
    super.key,
    required this.faces,
    required this.question,
    required this.caption,
    required this.strip,
    required this.answers,
    required this.onSkip,
  });

  final List<Widget> faces;
  final String question;
  final String caption;
  final Widget strip;
  final List<Widget> answers;
  final VoidCallback onSkip;

  @override
  Widget build(BuildContext context) => SingleChildScrollView(
    padding: const EdgeInsets.fromLTRB(Space.l, Space.s, Space.l, 2 * minTouchTarget),
    child: Card(
      color: context.palette.surface,
      margin: EdgeInsets.zero,
      child: Padding(
        padding: const EdgeInsets.symmetric(vertical: Space.l),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          spacing: Space.l,
          children: [
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: Space.l),
              child: Row(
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
            ),
            strip,
            Padding(
              padding: const EdgeInsets.symmetric(horizontal: Space.l),
              child: Row(
                spacing: Space.s,
                children: [for (final answer in answers) Expanded(child: answer)],
              ),
            ),
            Center(
              child: AppButton(emphasis: ButtonEmphasis.plain, onPressed: onSkip, label: 'Skip'),
            ),
          ],
        ),
      ),
    ),
  );
}
