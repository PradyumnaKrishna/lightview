// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';
import 'toast.dart';

/// Shown dimmed while [onPressed] is null.
typedef SheetAction = ({IconData icon, String label, VoidCallback? onPressed});

/// Actions added at the end once the sheet shows grow into place, so the others make way rather than jump;
/// an action that changes in its place just changes.
class ActionSheet extends StatefulWidget {
  const ActionSheet({super.key, required this.actions});

  final List<SheetAction> actions;

  /// On a wide screen the sheet keeps about a phone's width, in the middle.
  static const double maxWidth = 560;

  /// Pages count this in their own inset; it grows with the text size.
  static double heightFor(TextScaler text) => _fixed + 20 * text.scale(1).clamp(1.0, 2.0);

  static const double _fixed =
      (Space.s + _handleHeight + Space.xs) + (Space.s + IconSizes.regular + Space.s + Space.s) + Space.m;

  static const double _handleHeight = 4;

  @override
  State<ActionSheet> createState() => _ActionSheetState();
}

class _ActionSheetState extends State<ActionSheet> {
  late int _settled = widget.actions.length;

  @override
  void didUpdateWidget(ActionSheet old) {
    super.didUpdateWidget(old);
    if (widget.actions.length <= old.actions.length) _settled = widget.actions.length;
  }

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final height = ActionSheet.heightFor(MediaQuery.textScalerOf(context));
    final bottom = MediaQuery.paddingOf(context).bottom;
    // Toasts rise above the sheet while it shows, rather than under it.
    return ToastClearance(
      height: height + bottom,
      child: Center(
        heightFactor: 1,
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: ActionSheet.maxWidth),
          child: _sheet(palette, height, bottom),
        ),
      ),
    );
  }

  Widget _sheet(Palette palette, double height, double bottom) {
    return Container(
      margin: const EdgeInsets.symmetric(horizontal: Space.s),
      decoration: BoxDecoration(
        color: palette.raised,
        borderRadius: const BorderRadius.vertical(top: Radius.circular(Radii.xl)),
        boxShadow: Shadows.soft,
      ),
      padding: EdgeInsets.only(bottom: bottom),
      child: SizedBox(
        height: height,
        child: Column(
          children: [
            Container(
              margin: const EdgeInsets.only(top: Space.s, bottom: Space.xs),
              width: Space.xxl,
              height: ActionSheet._handleHeight,
              decoration: BoxDecoration(
                color: palette.muted.withValues(alpha: 0.4),
                borderRadius: BorderRadius.circular(Radii.pill),
              ),
            ),
            LayoutBuilder(
              builder: (context, constraints) => SingleChildScrollView(
                scrollDirection: Axis.horizontal,
                padding: const EdgeInsets.fromLTRB(Space.s, 0, Space.s, Space.m),
                child: ConstrainedBox(
                  constraints: BoxConstraints(minWidth: constraints.maxWidth - 2 * Space.s),
                  child: Row(
                    mainAxisAlignment: MainAxisAlignment.spaceEvenly,
                    children: [
                      for (final (i, action) in widget.actions.indexed)
                        i < _settled ? _Action(action) : _Joining(key: ValueKey(i), child: _Action(action)),
                    ],
                  ),
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _Action extends StatelessWidget {
  const _Action(this.action);

  final SheetAction action;

  @override
  Widget build(BuildContext context) {
    final color = action.onPressed == null ? context.palette.muted : context.palette.text;
    return ConstrainedBox(
      constraints: const BoxConstraints(minWidth: 84),
      child: InkWell(
        onTap: action.onPressed,
        borderRadius: BorderRadius.circular(Radii.m),
        child: Padding(
          padding: const EdgeInsets.symmetric(horizontal: Space.xs, vertical: Space.s),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              Icon(action.icon, color: color),
              const SizedBox(height: Space.s),
              Text(action.label, style: Theme.of(context).textTheme.labelLarge?.copyWith(color: color), maxLines: 1),
            ],
          ),
        ),
      ),
    );
  }
}

class _Joining extends StatelessWidget {
  const _Joining({super.key, required this.child});

  final Widget child;

  @override
  Widget build(BuildContext context) => TweenAnimationBuilder<double>(
    tween: Tween(begin: 0, end: 1),
    duration: Motion.normal,
    curve: Motion.enter,
    builder: (context, t, child) => ClipRect(
      child: Align(
        alignment: Alignment.centerLeft,
        widthFactor: t,
        child: Opacity(opacity: t, child: child),
      ),
    ),
    child: child,
  );
}
