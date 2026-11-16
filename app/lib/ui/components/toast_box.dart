// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';
import '../typography.dart';

class ToastBox extends StatelessWidget {
  const ToastBox({super.key, required this.icon, required this.child, this.trailing, this.onTap});

  final Widget icon;
  final Widget child;
  final Widget? trailing;
  final VoidCallback? onTap;

  /// A thin outline, half strength, so the box keeps an edge on a page of its own colour.
  static const double _outlineOpacity = .5;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final theme = Theme.of(context);
    final colors = theme.colorScheme;
    final trailing = this.trailing;
    return Material(
      color: colors.surfaceContainer,
      shape: RoundedRectangleBorder(
        borderRadius: const BorderRadius.all(Radius.circular(Space.l)),
        side: BorderSide(color: colors.outline.withValues(alpha: _outlineOpacity)),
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
                  style: theme.textTheme.labelLarge?.merge(context.textStyles.strong).copyWith(color: palette.accent),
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
