// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import 'palette.dart';

ThemeData appTheme(Brightness brightness) {
  final palette = brightness == Brightness.dark ? Palette.dark : Palette.light;
  // The palette comes from this same scheme, so Material widgets and the app's own agree.
  final scheme = Palette.scheme(brightness);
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
