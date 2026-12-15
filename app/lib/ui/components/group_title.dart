// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';
import 'section_header.dart';

class GroupTitle extends StatelessWidget {
  const GroupTitle(this.title, {super.key, this.subtitle, this.divider = true});

  final String title;
  final String? subtitle;

  final bool divider;

  @override
  Widget build(BuildContext context) {
    final subtitle = this.subtitle;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        if (divider) const Divider(height: Space.xxl),
        SectionHeader(title, padding: EdgeInsets.fromLTRB(Space.l, divider ? Space.xs : Space.l, Space.l, Space.s)),
        if (subtitle != null)
          Padding(
            padding: const EdgeInsets.fromLTRB(Space.l, 0, Space.l, Space.s),
            child: Text(
              subtitle,
              style: Theme.of(context).textTheme.bodyMedium?.copyWith(color: context.palette.muted),
            ),
          ),
      ],
    );
  }
}
