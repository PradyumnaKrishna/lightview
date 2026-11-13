// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../tokens.dart';

class Spinner extends StatelessWidget {
  const Spinner({super.key, this.size = IconSizes.small, this.color, this.value});

  final double size;
  final Color? color;
  final double? value;

  @override
  Widget build(BuildContext context) => SizedBox.square(
    dimension: size,
    // Thinner below an icon's regular size, so a small ring keeps an open middle.
    child: CircularProgressIndicator(strokeWidth: size < IconSizes.regular ? 2 : 2.5, color: color, value: value),
  );
}
