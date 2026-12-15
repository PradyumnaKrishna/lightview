// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';
import '../typography.dart';

/// A muted paragraph that explains a page or a part of it, at the page's inset.
class PageNote extends StatelessWidget {
  const PageNote(
    this.text, {
    super.key,
    this.icon,
    this.padding = const EdgeInsets.symmetric(horizontal: Space.l, vertical: Space.s),
  });

  final String text;
  final IconData? icon;
  final EdgeInsets padding;

  @override
  Widget build(BuildContext context) {
    final note = Text(text, style: context.textStyles.muted);
    return Padding(
      padding: padding,
      child: switch (icon) {
        null => note,
        final icon => Row(
          crossAxisAlignment: CrossAxisAlignment.start,
          spacing: Space.m,
          children: [
            Icon(icon, size: IconSizes.small, color: context.palette.muted),
            Expanded(child: note),
          ],
        ),
      },
    );
  }
}
