// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

typedef SectionAction = ({String label, VoidCallback onPressed});

/// The one heading above a group of rows. [text] stays in sentence case; the heading shows it in
/// capitals, and a screen reader reads it as written.
class SectionHeader extends StatelessWidget {
  const SectionHeader(
    this.text, {
    super.key,
    this.action,
    this.padding = const EdgeInsets.fromLTRB(Space.l, Space.xl, Space.l, Space.s),
  });

  /// Nearer what is above it.
  const SectionHeader.close(this.text, {super.key})
    : action = null,
      padding = const EdgeInsets.fromLTRB(Space.l, Space.m, Space.l, Space.s);

  final String text;
  final SectionAction? action;
  final EdgeInsets padding;

  @override
  Widget build(BuildContext context) {
    final action = this.action;
    final label = Semantics(
      header: true,
      label: text,
      child: ExcludeSemantics(
        child: Text(
          text.toUpperCase(),
          style: Theme.of(context).textTheme.labelMedium
              ?.copyWith(color: context.palette.muted, letterSpacing: 0.8, fontWeight: FontWeight.w500),
        ),
      ),
    );
    if (action == null) return Padding(padding: padding, child: label);
    return Padding(
      padding: padding.copyWith(right: Space.xs),
      child: Row(
        children: [
          Expanded(child: label),
          TextButton(
            onPressed: action.onPressed,
            style: TextButton.styleFrom(textStyle: Theme.of(context).textTheme.labelMedium),
            child: Text(action.label),
          ),
        ],
      ),
    );
  }
}
