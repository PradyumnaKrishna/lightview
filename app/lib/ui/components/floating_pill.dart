// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

/// A control floating over content: an [icon] alone draws a circle, a [label] a pill. Every one
/// shares a height, surface and shadow, so controls side by side line up. Without [onPressed] it
/// only shows something.
class FloatingPill extends StatelessWidget {
  const FloatingPill({
    super.key,
    this.icon,
    this.label,
    this.tooltip,
    this.onPressed,
    this.height = ControlSizes.floating,
  }) : assert(icon != null || label != null);

  final IconData? icon;
  final Widget? label;
  final String? tooltip;
  final VoidCallback? onPressed;
  final double height;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final label = this.label;
    final icon = this.icon;
    final onPressed = this.onPressed;
    Widget pill = Material(
      color: palette.raised,
      shape: const StadiumBorder(),
      elevation: Elevations.floating,
      clipBehavior: Clip.antiAlias,
      child: InkWell(
        onTap: onPressed,
        child: ConstrainedBox(
          constraints: BoxConstraints(minWidth: height, minHeight: height),
          child: Padding(
            padding: EdgeInsets.symmetric(horizontal: label == null ? 0 : Space.m),
            child: IconTheme.merge(
              data: IconThemeData(
                color: palette.text,
                size: height < minTouchTarget ? IconSizes.compact : IconSizes.regular,
              ),
              child: DefaultTextStyle.merge(
                style: Theme.of(context).textTheme.labelLarge?.copyWith(color: palette.text),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  mainAxisAlignment: MainAxisAlignment.center,
                  spacing: Space.s,
                  children: [?(icon == null ? null : Icon(icon)), ?label],
                ),
              ),
            ),
          ),
        ),
      ),
    );
    final tooltip = this.tooltip;
    if (tooltip != null) pill = Tooltip(message: tooltip, child: pill);
    if (height >= minTouchTarget) return pill;
    // Laid out at a touch target's height, so small pills line up with each other and their margin
    // still takes taps.
    pill = Padding(padding: EdgeInsets.all((minTouchTarget - height) / 2), child: pill);
    return onPressed == null
        ? pill
        : GestureDetector(behavior: HitTestBehavior.opaque, excludeFromSemantics: true, onTap: onPressed, child: pill);
  }
}
