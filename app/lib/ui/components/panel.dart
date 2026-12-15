// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../palette.dart';
import '../tokens.dart';

/// A summary at the top of a page: what is happening now, with its action.
class Panel extends StatelessWidget {
  const Panel({
    super.key,
    required this.child,
    this.margin = const EdgeInsets.all(Space.l),
    this.padding = const EdgeInsets.all(Space.l),
  });

  final Widget child;
  final EdgeInsets margin;
  final EdgeInsets padding;

  @override
  Widget build(BuildContext context) => Padding(
    padding: margin,
    child: Material(
      color: context.palette.surface,
      shape: const RoundedRectangleBorder(borderRadius: BorderRadius.all(Radius.circular(Radii.l))),
      clipBehavior: Clip.antiAlias,
      child: Padding(padding: padding, child: child),
    ),
  );
}
