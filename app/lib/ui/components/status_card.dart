// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import 'list_row.dart';
import 'panel.dart';

class StatusCard extends StatelessWidget {
  const StatusCard({super.key, required this.icon, required this.text, this.action, this.onTap});

  final IconData icon;
  final String text;
  final Widget? action;
  final VoidCallback? onTap;

  @override
  Widget build(BuildContext context) {
    return Panel(
      padding: EdgeInsets.zero,
      child: ListRow(
        icon: icon,
        iconColor: context.palette.accent,
        title: text,
        trailing: action,
        chevron: onTap != null && action == null,
        onTap: onTap,
      ),
    );
  }
}
