// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';
import 'icon_action.dart';
import 'toast.dart';

/// A [destructive] action is red.
class PillAction {
  const PillAction({required this.icon, required this.label, required this.onPressed, this.destructive = false});

  final IconData icon;
  final String label;
  final VoidCallback onPressed;
  final bool destructive;
}

/// What can be done with a page, or with what is selected on it, as icons floating at its foot; each tells its name on a
/// long press. [named] ones have it under them and stand well apart, for a few actions whose mix-up would cost. An
/// action that can't be used is left out rather than dimmed.
class ActionPill extends StatelessWidget {
  const ActionPill({super.key, required this.actions, this.named = false});

  final List<PillAction> actions;
  final bool named;

  static const double _height = minTouchTarget + Space.s;

  /// What a page's content leaves free under itself.
  static const double clearance = _height + Space.l + Space.l;

  static const double _nameLine = 16;

  @override
  Widget build(BuildContext context) {
    final palette = context.palette;
    final bottom = MediaQuery.paddingOf(context).bottom;
    final height = named ? _height + Space.xs + MediaQuery.textScalerOf(context).scale(_nameLine) - Space.m : _height;
    return ToastClearance(
      height: height + Space.l + bottom,
      child: Padding(
        padding: EdgeInsets.fromLTRB(Space.l, 0, Space.l, Space.l + bottom),
        child: Center(
          heightFactor: 1,
          child: Material(
            color: palette.raised,
            elevation: Elevations.floating,
            shape: const RoundedRectangleBorder(borderRadius: BorderRadius.all(Radius.circular(Radii.xl))),
            clipBehavior: Clip.antiAlias,
            child: ConstrainedBox(
              constraints: BoxConstraints(minHeight: height),
              child: Padding(
                padding: EdgeInsets.symmetric(horizontal: named ? Space.xl : Space.l),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  spacing: named ? Space.xxl + Space.l : Space.l,
                  children: [
                    for (final action in actions)
                      if (action.destructive ? palette.danger : palette.text case final color)
                        named
                            ? IconAction(
                                icon: action.icon,
                                label: action.label,
                                onPressed: action.onPressed,
                                color: color,
                              )
                            : IconButton(
                                icon: Icon(action.icon),
                                color: color,
                                tooltip: action.label,
                                onPressed: action.onPressed,
                              ),
                  ],
                ),
              ),
            ),
          ),
        ),
      ),
    );
  }
}
