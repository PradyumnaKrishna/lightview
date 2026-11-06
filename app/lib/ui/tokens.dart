// SPDX-License-Identifier: GPL-3.0-or-later

abstract final class Space {
  static const double gap = 2;
  static const double xs = 4;
  static const double s = 8;
  static const double m = 12;
  static const double l = 16;
  static const double xl = 24;
  static const double xxl = 32;
}

/// Corner radii.
abstract final class Radii {
  static const double s = 8;
  static const double m = 12;
  static const double l = 20;

  static const double xl = 24;

  static const double pill = 999;
}

/// Icon sizes: small for badges and chips, regular for actions, large for empty and error states.
abstract final class IconSizes {
  static const double small = 18;
  static const double regular = 24;
  static const double large = 48;
}

const double minTouchTarget = 48;

/// Animation durations: quick for feedback, normal for changes of state, slow for page-level moves.
abstract final class Motion {
  static const Duration fast = Duration(milliseconds: 120);
  static const Duration normal = Duration(milliseconds: 220);
  static const Duration slow = Duration(milliseconds: 360);
}
