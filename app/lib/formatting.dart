// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

/// Decimal units, matching how storage and data plans are usually quoted.
String formatBytes(int bytes) {
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  var value = bytes.toDouble();
  var unit = 0;
  while (value >= 1000 && unit < units.length - 1) {
    value /= 1000;
    unit++;
  }
  final digits = unit == 0 || value >= 100 ? 0 : 1;
  return '${value.toStringAsFixed(digits)} ${units[unit]}';
}

/// "0:07", "12:34", "1:02:03".
String formatDuration(Duration d) {
  final minutes = d.inMinutes.remainder(60).toString().padLeft(d.inHours > 0 ? 2 : 1, '0');
  final seconds = d.inSeconds.remainder(60).toString().padLeft(2, '0');
  return d.inHours > 0 ? '${d.inHours}:$minutes:$seconds' : '$minutes:$seconds';
}

/// Short local date and time, e.g. "24 Oct 2026, 07:45".
String formatMoment(BuildContext context, int epochMillis) {
  final moment = DateTime.fromMillisecondsSinceEpoch(epochMillis);
  final localizations = MaterialLocalizations.of(context);
  return '${localizations.formatShortDate(moment)}, '
      '${localizations.formatTimeOfDay(TimeOfDay.fromDateTime(moment))}';
}
