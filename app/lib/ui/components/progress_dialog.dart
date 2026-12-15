// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import '../tokens.dart';
import 'progress_line.dart';

/// Whoever shows it closes it when the work ends; [actions] only stop the work or hide the dialog.
/// [percent] shows [fraction] as text beside the line, and [lines] follow it.
class ProgressDialog extends StatelessWidget {
  const ProgressDialog({
    super.key,
    required this.title,
    this.fraction,
    this.percent,
    this.lines = const [],
    this.actions = const [],
  });

  final String title;
  final double? fraction;
  final String? percent;
  final List<String> lines;
  final List<Widget> actions;

  @override
  Widget build(BuildContext context) {
    final percent = this.percent;
    return AlertDialog(
      scrollable: true,
      title: Text(title),
      content: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.start,
        spacing: Space.s,
        children: [
          if (percent == null)
            ProgressLine(value: fraction)
          else
            Row(
              spacing: Space.m,
              children: [
                Expanded(child: ProgressLine(value: fraction)),
                Text(percent),
              ],
            ),
          for (final line in lines) Text(line),
        ],
      ),
      actions: actions.isEmpty ? null : actions,
    );
  }
}
