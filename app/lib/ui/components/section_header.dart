// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

class SectionHeader extends StatelessWidget {
  const SectionHeader(
    this.text, {
    super.key,
    this.padding = const EdgeInsets.fromLTRB(Space.l, Space.xl, Space.l, Space.s),
  });

  final String text;
  final EdgeInsets padding;

  @override
  Widget build(BuildContext context) => Padding(
    padding: padding,
    child: Text(text, style: Theme.of(context).textTheme.titleSmall?.copyWith(color: context.palette.muted)),
  );
}
