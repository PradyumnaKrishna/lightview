// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';
import '../typography.dart';
import 'progress_line.dart';

/// A plain row for settings and lists, after Signal: an optional [icon], a [title], an
/// optional [subtitle] and [trailing] widget; a [progress] (0 to 1) draws a bar under the
/// subtitle. [destructive] rows read in the danger colour, and a [failed] row's subtitle does.
/// In a list whose rows can be selected, [onLongPress] starts selecting and [selected]
/// marks a chosen row.
class ListRow extends StatelessWidget {
  const ListRow({
    super.key,
    required this.title,
    this.subtitle,
    this.progress,
    this.icon,
    this.iconColor,
    this.trailing,
    this.onTap,
    this.onLongPress,
    this.selected = false,
    this.destructive = false,
    this.failed = false,
  });

  final String title;
  final String? subtitle;
  final double? progress;
  final IconData? icon;

  final Color? iconColor;
  final Widget? trailing;
  final VoidCallback? onTap;
  final VoidCallback? onLongPress;
  final bool selected;
  final bool destructive;
  final bool failed;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final subtitle = this.subtitle;
    final subtitleStyle = failed ? context.textStyles.danger : context.textStyles.muted;
    return ListTile(
      contentPadding: const EdgeInsets.symmetric(horizontal: Space.l),
      leading: icon == null ? null : Icon(icon, color: iconColor ?? (destructive ? palette.danger : palette.muted)),
      title: Text(title, style: destructive ? context.textStyles.danger : TextStyle(color: palette.text)),
      subtitle: switch ((subtitle, progress)) {
        (null, _) => null,
        (final text?, null) => Text(text, style: subtitleStyle),
        (final text?, final value?) => Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          spacing: Space.s,
          children: [
            Text(text, style: subtitleStyle),
            ProgressLine(value: value),
          ],
        ),
      },
      trailing: trailing,
      onTap: onTap,
      onLongPress: onLongPress,
      selected: selected,
    );
  }
}
