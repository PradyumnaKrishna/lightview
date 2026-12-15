// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';
import 'toast.dart';

/// The buttons that finish a page or a step, across its foot and above the system's bar; toasts rise
/// above them. [children] share the width; [leading] keeps its own, such as a plain Skip.
class BottomActions extends StatelessWidget {
  const BottomActions({super.key, this.leading, required this.children});

  final Widget? leading;
  final List<Widget> children;

  static const _maxWidth = 600.0;

  @override
  Widget build(BuildContext context) {
    final bottom = MediaQuery.paddingOf(context).bottom;
    final height = 2 * Space.m + MediaQuery.textScalerOf(context).scale(minTouchTarget);
    return ToastClearance(
      height: height + bottom,
      child: DecoratedBox(
        decoration: BoxDecoration(
          color: context.palette.background,
          border: Border(top: BorderSide(color: context.palette.divider)),
        ),
        child: Padding(
          padding: EdgeInsets.fromLTRB(Space.l, Space.m, Space.l, Space.m + bottom),
          child: Center(
            heightFactor: 1,
            child: ConstrainedBox(
              constraints: const BoxConstraints(maxWidth: _maxWidth),
              child: Row(
                spacing: Space.s,
                children: [
                  ?leading,
                  for (final child in children) Expanded(child: child),
                ],
              ),
            ),
          ),
        ),
      ),
    );
  }
}
