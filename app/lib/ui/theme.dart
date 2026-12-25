// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import 'page_motion.dart';
import 'palette.dart';
import 'tokens.dart';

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
    popupMenuTheme: PopupMenuThemeData(
      color: palette.raised,
      elevation: Elevations.floating,
      shape: const RoundedRectangleBorder(borderRadius: BorderRadius.all(Radius.circular(Radii.m))),
    ),
    menuTheme: MenuThemeData(
      style: MenuStyle(
        backgroundColor: WidgetStatePropertyAll(palette.raised),
        elevation: const WidgetStatePropertyAll(Elevations.floating),
        shape: const WidgetStatePropertyAll(
          RoundedRectangleBorder(borderRadius: BorderRadius.all(Radius.circular(Radii.m))),
        ),
      ),
    ),
    menuButtonTheme: MenuButtonThemeData(style: ButtonStyle(iconColor: WidgetStatePropertyAll(palette.text))),
    pageTransitionsTheme: const PageTransitionsTheme(builders: {TargetPlatform.android: PageMotion()}),
    splashFactory: InkSparkle.splashFactory,
    extensions: [palette],
  );
}
