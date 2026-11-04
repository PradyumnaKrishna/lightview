// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

/// A sheet docked at the bottom of a page: one row of [actions], scrolling sideways when
/// they outgrow the width, above a [summary] of what they act on (as in the
/// selection sheet). It keeps clear of the system navigation bar itself.
class ActionSheet extends StatelessWidget {
  const ActionSheet({super.key, required this.actions, required this.summary});

  final List<Widget> actions;
  final Widget summary;

  /// The sheet's height above the bottom inset, which pages count in their own inset; it
  /// grows with the text size, as its labels and summary do.
  static double heightFor(TextScaler text) => 112 + 56 * text.scale(1).clamp(1.0, 2.0);

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    return Material(
      color: palette.raised,
      elevation: 8,
      borderRadius: const BorderRadius.vertical(top: Radius.circular(Radii.l)),
      child: Padding(
        padding: EdgeInsets.only(bottom: MediaQuery.paddingOf(context).bottom),
        child: SizedBox(
          height: heightFor(MediaQuery.textScalerOf(context)),
          child: Column(
            children: [
              // No drag handle: the sheet is docked, not dragged.
              const SizedBox(height: Space.m),
              SingleChildScrollView(
                scrollDirection: Axis.horizontal,
                padding: const EdgeInsets.symmetric(horizontal: Space.s),
                child: Row(children: actions),
              ),
              Divider(height: Space.l, color: palette.divider),
              Expanded(
                child: Padding(
                  padding: const EdgeInsets.symmetric(horizontal: Space.l),
                  child: Align(alignment: Alignment.topLeft, child: summary),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}
