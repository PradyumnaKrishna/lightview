// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

/// A plain row for settings and lists, after Signal: an optional [icon], a [title], an
/// optional [subtitle] and [trailing] widget. [destructive] rows read in the danger colour.
class ListRow extends StatelessWidget {
  const ListRow({
    super.key,
    required this.title,
    this.subtitle,
    this.icon,
    this.iconColor,
    this.trailing,
    this.onTap,
    this.destructive = false,
  });

  final String title;
  final String? subtitle;
  final IconData? icon;

  final Color? iconColor;
  final Widget? trailing;
  final VoidCallback? onTap;
  final bool destructive;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final subtitle = this.subtitle;
    return ListTile(
      contentPadding: const EdgeInsets.symmetric(horizontal: Space.l),
      leading: icon == null ? null : Icon(icon, color: iconColor ?? (destructive ? palette.danger : palette.muted)),
      title: Text(title, style: TextStyle(color: destructive ? palette.danger : palette.text)),
      subtitle: subtitle == null ? null : Text(subtitle, style: TextStyle(color: palette.muted)),
      trailing: trailing,
      onTap: onTap,
    );
  }
}
