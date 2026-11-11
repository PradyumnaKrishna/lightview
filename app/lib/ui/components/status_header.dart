// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

class StatusHeader extends StatelessWidget {
  const StatusHeader({
    super.key,
    required this.ok,
    required this.title,
    this.icon,
    this.lines = const [],
    this.actions = const [],
  });

  final bool ok;

  final IconData? icon;
  final String title;
  final List<String> lines;
  final List<Widget> actions;

  /// The icon's size; rows under the header line theirs up with it.
  static const iconSize = 36.0;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final text = Theme.of(context).textTheme;
    return Padding(
      padding: const EdgeInsets.fromLTRB(Space.l, Space.l, Space.l, Space.xs),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Icon(
            icon ?? (ok ? Icons.check_circle_outline : Icons.warning_amber_rounded),
            size: iconSize,
            color: ok ? palette.accent : palette.danger,
          ),
          const SizedBox(height: Space.m),
          Text(title, style: text.titleLarge),
          if (lines.isNotEmpty) ...[
            const SizedBox(height: Space.s),
            Text(lines.join('\n'), style: text.bodyMedium?.copyWith(color: palette.muted)),
          ],
          if (actions.isNotEmpty) ...[
            const SizedBox(height: Space.l),
            Wrap(spacing: Space.s, runSpacing: Space.s, children: actions),
          ],
        ],
      ),
    );
  }
}
