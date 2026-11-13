// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';
import '../typography.dart';

class GroupTitle extends StatelessWidget {
  const GroupTitle(this.title, {super.key, this.subtitle, this.divider = true});

  final String title;
  final String? subtitle;

  final bool divider;

  @override
  Widget build(BuildContext context) {
    final text = Theme.of(context).textTheme;
    final subtitle = this.subtitle;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        if (divider) const Divider(height: Space.xxl),
        Padding(
          padding: EdgeInsets.fromLTRB(Space.l, divider ? Space.xs : Space.l, Space.l, Space.s),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            spacing: Space.xs,
            children: [
              Text(title, style: text.titleMedium?.merge(context.textStyles.strong)),
              if (subtitle != null) Text(subtitle, style: text.bodyMedium?.copyWith(color: context.palette.muted)),
            ],
          ),
        ),
      ],
    );
  }
}
