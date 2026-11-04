// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

/// A heading above a group of rows or tiles, inset like the rows around it.
class SectionHeader extends StatelessWidget {
  const SectionHeader(this.text, {super.key});

  final String text;

  @override
  Widget build(BuildContext context) => Padding(
    padding: const EdgeInsets.fromLTRB(Space.l, Space.xl, Space.l, Space.s),
    child: Text(text, style: Theme.of(context).textTheme.titleSmall?.copyWith(color: context.palette.muted)),
  );
}
