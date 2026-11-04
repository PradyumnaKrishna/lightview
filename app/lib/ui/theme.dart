// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import 'palette.dart';

ThemeData appTheme(Brightness brightness) {
  final palette = brightness == Brightness.dark ? Palette.dark : Palette.light;
  final scheme = ColorScheme.fromSeed(seedColor: palette.accent, brightness: brightness).copyWith(
    primary: palette.accent,
    onPrimary: palette.onAccent,
    surface: palette.surface,
    onSurface: palette.text,
    onSurfaceVariant: palette.muted,
    error: palette.danger,
    outlineVariant: palette.divider,
  );
  return ThemeData(
    colorScheme: scheme,
    scaffoldBackgroundColor: palette.background,
    dividerColor: palette.divider,
    // A plain bar: Material's tint on scroll clashes with the palette.
    appBarTheme: AppBarTheme(
      backgroundColor: palette.background,
      surfaceTintColor: Colors.transparent,
      scrolledUnderElevation: 0,
    ),
    splashFactory: InkSparkle.splashFactory,
    extensions: [palette],
  );
}
