// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../tokens.dart';
import 'progress_line.dart';

/// Has no actions: whoever shows it closes it when the work ends.
class ProgressDialog extends StatelessWidget {
  const ProgressDialog({super.key, required this.title, this.fraction, this.line});

  final String title;
  final double? fraction;
  final String? line;

  @override
  Widget build(BuildContext context) => AlertDialog(
    title: Text(title),
    content: Column(
      mainAxisSize: MainAxisSize.min,
      crossAxisAlignment: CrossAxisAlignment.start,
      spacing: Space.s,
      children: [
        ProgressLine(value: fraction),
        if (line case final line?) Text(line),
      ],
    ),
  );
}
