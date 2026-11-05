// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';

class StatusCard extends StatelessWidget {
  const StatusCard({super.key, required this.icon, required this.text, this.action, this.onTap});

  final IconData icon;
  final String text;
  final Widget? action;
  final VoidCallback? onTap;

  @override
  Widget build(BuildContext context) => Card(
    color: context.palette.surface,
    margin: EdgeInsets.zero,
    clipBehavior: Clip.antiAlias,
    child: ListTile(
      leading: Icon(icon, color: context.palette.accent),
      title: Text(text),
      trailing: action,
      onTap: onTap,
    ),
  );
}
