// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../../ui/components/toast_box.dart';

class ViewerPill extends StatelessWidget {
  const ViewerPill({super.key, required this.icon, required this.label, this.onTap});

  final Widget icon;
  final String label;
  final VoidCallback? onTap;

  @override
  Widget build(BuildContext context) => ToastBox(icon: icon, onTap: onTap, child: Text(label));
}
