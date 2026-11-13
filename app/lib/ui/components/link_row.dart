// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

class LinkRow extends StatelessWidget {
  const LinkRow({super.key, required this.icon, required this.title, required this.onTap});

  final IconData icon;
  final String title;
  final VoidCallback onTap;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    return ListTile(
      contentPadding: const EdgeInsets.symmetric(horizontal: Space.xl, vertical: Space.xs),
      leading: Icon(icon, color: palette.text),
      minLeadingWidth: IconSizes.regular,
      horizontalTitleGap: Space.xl,
      title: Text(title, style: Theme.of(context).textTheme.bodyLarge?.copyWith(color: palette.text)),
      onTap: onTap,
    );
  }
}
