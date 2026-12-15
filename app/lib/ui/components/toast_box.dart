// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../tokens.dart';

class ToastBox extends StatelessWidget {
  const ToastBox({super.key, required this.icon, required this.child, this.trailing, this.onTap});

  final Widget icon;
  final Widget child;
  final Widget? trailing;
  final VoidCallback? onTap;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final trailing = this.trailing;
    return Material(
      color: colors.surfaceContainer,
      shape: RoundedRectangleBorder(
        borderRadius: const BorderRadius.all(Radius.circular(Radii.l)),
        side: BorderSide(color: colors.outline.withValues(alpha: .5)),
      ),
      clipBehavior: Clip.antiAlias,
      child: InkWell(
        onTap: onTap,
        child: Padding(
          padding: EdgeInsets.fromLTRB(Space.l, Space.m, trailing == null ? Space.l : Space.s, Space.m),
          child: Row(
            mainAxisSize: MainAxisSize.min,
            children: [
              icon,
              const SizedBox(width: Space.m),
              Flexible(
                child: DefaultTextStyle.merge(
                  style: theme.textTheme.labelLarge?.copyWith(color: colors.onSurface),
                  child: child,
                ),
              ),
              if (trailing != null) ...[const SizedBox(width: Space.s), trailing],
            ],
          ),
        ),
      ),
    );
  }
}
