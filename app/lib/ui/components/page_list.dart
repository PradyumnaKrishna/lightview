// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:math' as math;

import 'package:flutter/material.dart';

import '../tokens.dart';
import 'page_scaffold.dart';

/// A page's list of rows, so every list page starts and ends alike. Where the page is wider than [width], the rows keep
/// to a column down its middle, while the whole page still scrolls; beside the list that opened it, they start under
/// its title.
class PageList extends StatelessWidget {
  const PageList({super.key, this.width = Columns.rows, this.below = 0, required this.children});

  final double width;

  /// More room under the last row, for what floats over the page.
  final double below;
  final List<Widget> children;

  @override
  Widget build(BuildContext context) => LayoutBuilder(
    builder: (context, space) => ListView(
      padding:
          (BesideList.of(context) ? EdgeInsets.zero : columnInsets(space.maxWidth, width)) +
          EdgeInsets.only(top: Space.s, bottom: Space.xl + below),
      children: children,
    ),
  );
}

/// What leaves a column of [width] in the middle of [space].
EdgeInsets columnInsets(double space, [double width = Columns.rows]) =>
    EdgeInsets.symmetric(horizontal: math.max(0, (space - width) / 2));
