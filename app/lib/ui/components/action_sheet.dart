// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';
import 'toast.dart';

typedef SheetAction = ({IconData icon, String label, VoidCallback onPressed});

class ActionSheet extends StatelessWidget {
  const ActionSheet({super.key, required this.actions, required this.summary});

  final List<SheetAction> actions;

  final String? summary;

  /// Pages count this in their own inset; it grows with the text size.
  static double heightFor(TextScaler text) => _fixed + _textLines * 20 * text.scale(1).clamp(1.0, 2.0);

  /// Handle (10 + 4 + 6), action padding and icon (10 + 24 + 8 + 10), the row's bottom
  /// padding and the summary's (12 + 12).
  static const double _fixed = 20 + 52 + 24;

  static const int _textLines = 2;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final text = Theme.of(context).textTheme;
    final height = heightFor(MediaQuery.textScalerOf(context));
    final bottom = MediaQuery.paddingOf(context).bottom;
    // Toasts rise above the sheet while it shows, rather than under it.
    return ToastClearance(height: height + bottom, child: _sheet(palette, text, height, bottom));
  }

  Widget _sheet(Palette palette, TextTheme text, double height, double bottom) {
    return Container(
      margin: const EdgeInsets.symmetric(horizontal: Space.s),
      decoration: BoxDecoration(
        color: palette.raised,
        borderRadius: const BorderRadius.vertical(top: Radius.circular(Radii.xl)),
        boxShadow: const [BoxShadow(color: Colors.black26, blurRadius: 8)],
      ),
      padding: EdgeInsets.only(bottom: bottom),
      child: SizedBox(
        height: height,
        child: Column(
          children: [
            Container(
              margin: const EdgeInsets.only(top: 10, bottom: 6),
              width: 32,
              height: 4,
              decoration: BoxDecoration(
                color: palette.muted.withValues(alpha: 0.4),
                borderRadius: BorderRadius.circular(2),
              ),
            ),
            SingleChildScrollView(
              scrollDirection: Axis.horizontal,
              padding: const EdgeInsets.fromLTRB(Space.s, 0, Space.s, Space.m),
              child: Row(children: [for (final action in actions) _Action(action)]),
            ),
            if (summary case final summary?)
              Padding(
                padding: const EdgeInsets.symmetric(horizontal: Space.l),
                child: Align(
                  alignment: Alignment.centerLeft,
                  child: Text(
                    summary,
                    maxLines: 1,
                    overflow: TextOverflow.ellipsis,
                    style: text.bodyMedium?.copyWith(color: palette.muted),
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
  Widget build(BuildContext context) => ConstrainedBox(
    constraints: const BoxConstraints(minWidth: 84),
    child: InkWell(
      onTap: action.onPressed,
      borderRadius: BorderRadius.circular(Radii.m),
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: Space.xs, vertical: 10),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Icon(action.icon, color: context.palette.text),
            const SizedBox(height: Space.s),
            Text(action.label, style: Theme.of(context).textTheme.labelLarge, maxLines: 1),
          ],
        ),
      ),
    ),
  );
}
