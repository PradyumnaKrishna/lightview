// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../../ui/components/toast.dart';
import '../../ui/palette.dart';
import '../../ui/tokens.dart';

typedef PillAction = ({IconData icon, String label, VoidCallback onPressed});

/// What can be done with a page, or with what is selected on it, as icons floating at its foot; each tells its
/// name on a long press. An action that can't be used is left out rather than dimmed.
class ActionPill extends StatelessWidget {
  const ActionPill({super.key, required this.actions});

  final List<PillAction> actions;

  static const double _height = minTouchTarget + Space.s;

  /// What a page's content leaves free under itself.
  static const double clearance = _height + Space.l + Space.l;

  @override
  Widget build(BuildContext context) {
    final bottom = MediaQuery.paddingOf(context).bottom;
    return ToastClearance(
      height: _height + Space.l + bottom,
      child: Padding(
        padding: EdgeInsets.fromLTRB(Space.l, 0, Space.l, Space.l + bottom),
        child: Center(
          heightFactor: 1,
          child: Material(
            color: context.palette.raised,
            elevation: Elevations.floating,
            shape: const RoundedRectangleBorder(borderRadius: BorderRadius.all(Radius.circular(Radii.xl))),
            clipBehavior: Clip.antiAlias,
            child: SizedBox(
              height: _height,
              child: Padding(
                padding: const EdgeInsets.symmetric(horizontal: Space.l),
                child: Row(
                  mainAxisSize: MainAxisSize.min,
                  spacing: Space.l,
                  children: [
                    for (final action in actions)
                      IconButton(
                        icon: Icon(action.icon),
                        color: context.palette.text,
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
