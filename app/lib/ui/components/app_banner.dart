// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';

/// A banner above [child] while there is a [message]. It takes the status bar's inset and [child] then
/// has none, so a banner inside another's [child] sits right under it. Shown or not, [child] keeps its
/// place in the tree and so its state.
class AppBanner extends StatelessWidget {
  const AppBanner({super.key, required this.message, required this.actions, required this.child});

  final String? message;
  final List<Widget> actions;
  final Widget child;

  @override
  Widget build(BuildContext context) {
    final message = this.message;
    return Column(
      children: [
        if (message != null)
          SafeArea(
            bottom: false,
            child: MaterialBanner(content: Text(message), backgroundColor: context.palette.raised, actions: actions),
          ),
        Expanded(
          key: const ValueKey('below'),
          child: MediaQuery.removePadding(context: context, removeTop: message != null, child: child),
        ),
      ],
    );
  }
}
