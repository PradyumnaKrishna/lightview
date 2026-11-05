// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

/// Components read colours only through [PaletteContext.palette], so light and dark stay
/// consistent.
@immutable
class Palette extends ThemeExtension<Palette> {
  const Palette({
    required this.background,
    required this.surface,
    required this.raised,
    required this.text,
    required this.muted,
    required this.accent,
    required this.onAccent,
    required this.danger,
    required this.divider,
    required this.placeholder,
    required this.onMedia,
    required this.scrim,
  });

  /// Behind everything.
  final Color background;

  /// Cards, sheets and rows.
  final Color surface;

  final Color raised;
  final Color text;

  /// Secondary text and icons.
  final Color muted;
  final Color accent;
  final Color onAccent;
  final Color danger;
  final Color divider;

  /// A tile with no image yet.
  final Color placeholder;

  final Color onMedia;

  /// Behind controls over media, such as the viewer's pills and bar gradients.
  final Color scrim;

  /// Okabe and Ito's set, told apart with any colour vision.
  static const series = [
    Color(0xFF0072B2),
    Color(0xFFE69F00),
    Color(0xFF009E73),
    Color(0xFFCC79A7),
    Color(0xFF56B4E9),
    Color(0xFFD55E00),
  ];

  static const light = Palette(
    background: Color(0xFFFAFAF9),
    surface: Color(0xFFFFFFFF),
    raised: Color(0xFFF1F1EF),
    text: Color(0xFF1C1C1A),
    muted: Color(0xFF6B6B66),
    accent: Color(0xFF2F5BD3),
    onAccent: Color(0xFFFFFFFF),
    danger: Color(0xFFC0392B),
    divider: Color(0xFFE6E6E3),
    placeholder: Color(0xFFE9E9E6),
    onMedia: Color(0xFFFFFFFF),
    scrim: Color(0x8A000000),
  );

  static const dark = Palette(
    background: Color(0xFF111110),
    surface: Color(0xFF1B1B1A),
    raised: Color(0xFF262624),
    text: Color(0xFFEDEDEA),
    muted: Color(0xFF9B9B95),
    accent: Color(0xFF8AA8FF),
    onAccent: Color(0xFF0D1B40),
    danger: Color(0xFFFF8A7A),
    divider: Color(0xFF2C2C2A),
    placeholder: Color(0xFF242422),
    onMedia: Color(0xFFFFFFFF),
    scrim: Color(0x8A000000),
  );

  List<Color> get _all => [
    background,
    surface,
    raised,
    text,
    muted,
    accent,
    onAccent,
    danger,
    divider,
    placeholder,
    onMedia,
    scrim,
  ];

  static Palette _from(List<Color> c) => Palette(
    background: c[0],
    surface: c[1],
    raised: c[2],
    text: c[3],
    muted: c[4],
    accent: c[5],
    onAccent: c[6],
    danger: c[7],
    divider: c[8],
    placeholder: c[9],
    onMedia: c[10],
    scrim: c[11],
  );

  @override
  Palette copyWith() => this;

  @override
  Palette lerp(Palette? other, double t) {
    if (other == null) return this;
    final to = other._all;
    return _from([for (final (i, c) in _all.indexed) Color.lerp(c, to[i], t)!]);
  }
}

/// `context.palette`, for the current theme's colours.
extension PaletteContext on BuildContext {
  Palette get palette => Theme.of(this).extension<Palette>()!;
}
