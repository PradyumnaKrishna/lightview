// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/animation.dart';
import 'package:flutter/painting.dart';

abstract final class Space {
  static const double gap = 2;
  static const double xs = 4;
  static const double s = 8;
  static const double m = 12;
  static const double l = 16;
  static const double xl = 24;
  static const double xxl = 32;
}

/// Android's window size classes, by width. A phone upright is below [medium], a tablet upright below [expanded].
abstract final class Breakpoints {
  static const double medium = 600;
  static const double expanded = 840;
}

/// How wide a page's content grows, on a window with room for more.
abstract final class Columns {
  /// Rows, so what is at a row's end sits near its title.
  static const double rows = 528;

  static const double library = 840;
}

abstract final class Radii {
  static const double xs = 4;
  static const double s = 8;
  static const double m = 12;
  static const double l = 20;

  static const double xl = 24;

  static const double faceMark = 0.22;

  static const double pill = 999;
}

abstract final class IconSizes {
  static const double badge = 14;
  static const double small = 18;
  static const double compact = 20;
  static const double regular = 24;
  static const double large = 48;
}

abstract final class FaceSizes {
  static const double chip = 22;

  /// Overlapping in a stack beside a row's title.
  static const double stack = 32;

  static const double row = 40;
  static const double tile = 56;

  /// In Library's People row.
  static const double strip = 88;

  /// In the viewer's details, where a face is picked from the photo.
  static const double detail = 64;

  static const double header = 72;

  /// On Choose cover, as it would look.
  static const double cover = 148;

  /// A grid cell at most: three across a phone, five across a tablet.
  static const double grid = 120;
}

abstract final class ControlSizes {
  /// Their touch area still reaches [minTouchTarget].
  static const double compact = 36;

  /// Controls floating over content, such as the timeline's count, date and menu.
  static const double floating = 40;
}

abstract final class Elevations {
  static const double floating = 3;
}

abstract final class Opacities {
  static const double disabled = 0.38;
}

abstract final class Shadows {
  static const soft = [BoxShadow(color: Color(0x42000000), blurRadius: 8)];

  static const tight = [BoxShadow(color: Color(0x42000000), blurRadius: 3)];
}

const double minTouchTarget = 48;

abstract final class Motion {
  static const Duration fast = Duration(milliseconds: 120);
  static const Duration normal = Duration(milliseconds: 220);
  static const Duration slow = Duration(milliseconds: 360);

  static const Curve standard = Curves.easeOut;
  static const Curve enter = Curves.easeOutCubic;
  static const Curve exit = Curves.easeInCubic;
}
