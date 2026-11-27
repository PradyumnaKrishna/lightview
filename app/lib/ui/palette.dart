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
    required this.success,
    required this.divider,
    required this.placeholder,
    required this.onMedia,
    required this.onMediaMuted,
    required this.mediaBackground,
    required this.scrim,
    required this.shade,
    required this.matte,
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

  /// Something done, such as a success toast's check.
  final Color success;
  final Color divider;

  /// A tile with no image yet.
  final Color placeholder;

  final Color onMedia;

  /// Secondary text over media, such as the viewer's date under its title.
  final Color onMediaMuted;

  final Color mediaBackground;

  final Color scrim;

  final Color shade;

  /// The viewer's round buttons over a photo: a solid charcoal, readable over a bright
  /// photo and still visible over black.
  final Color matte;

  /// Okabe and Ito's set, told apart with any colour vision.
  static const series = [
    Color(0xFF0072B2),
    Color(0xFFE69F00),
    Color(0xFF009E73),
    Color(0xFFCC79A7),
    Color(0xFF56B4E9),
    Color(0xFFD55E00),
    Color(0xFFF0E442),
  ];

  /// The app's colour scheme for [brightness]: graphite, Material's monochrome scheme, on a
  /// plain page, black in dark mode (OLED friendly) and white in light. What sits on the page
  /// (cards, library tiles, the nav pill, sheets, bubbles) is one step of grey, #1C1C1E or
  /// #F2F2F7, as iOS and Signal do. Colour appears only where it means something: action
  /// blue, danger red (Material tones 40 on white, 80 on black).
  static ColorScheme scheme(Brightness brightness) {
    final dark = brightness == Brightness.dark;
    final step = dark ? const Color(0xFF1C1C1E) : const Color(0xFFF2F2F7);
    return ColorScheme.fromSeed(
      seedColor: Colors.grey,
      brightness: brightness,
      dynamicSchemeVariant: DynamicSchemeVariant.monochrome,
    ).copyWith(
      primary: dark ? const Color(0xFFADC6FF) : const Color(0xFF005BC1),
      onPrimary: dark ? const Color(0xFF002E69) : Colors.white,
      primaryContainer: dark ? const Color(0xFF004493) : const Color(0xFFD8E2FF),
      onPrimaryContainer: dark ? const Color(0xFFD8E2FF) : const Color(0xFF001A41),
      error: dark ? const Color(0xFFFFB4AA) : const Color(0xFFA7382D),
      onError: dark ? const Color(0xFF660605) : Colors.white,
      surface: dark ? Colors.black : Colors.white,
      surfaceContainerLowest: step,
      surfaceContainerLow: step,
      surfaceContainer: step,
      surfaceContainerHigh: step,
      surfaceContainerHighest: step,
      onSurface: dark ? Colors.white : Colors.black,
      onSurfaceVariant: dark ? const Color(0xFFC6C6C6) : const Color(0xFF474747),
      outline: dark ? const Color(0xFF919191) : const Color(0xFF777777),
      outlineVariant: dark ? const Color(0xFF474747) : const Color(0xFFC6C6C6),
    );
  }

  /// The palette for [brightness], from [scheme].
  factory Palette.of(Brightness brightness) {
    final scheme = Palette.scheme(brightness);
    final dark = brightness == Brightness.dark;
    return Palette(
      background: scheme.surface,
      surface: scheme.surfaceContainerLow,
      raised: scheme.surfaceContainerHigh,
      text: scheme.onSurface,
      muted: scheme.onSurfaceVariant,
      accent: scheme.primary,
      onAccent: scheme.onPrimary,
      danger: scheme.error,
      success: dark ? const Color(0xFF72DD7F) : const Color(0xFF006E28),
      divider: scheme.outlineVariant,
      // Tiles still loading show a flat grey, so the grid keeps its
      // shape on the page.
      placeholder: dark ? const Color(0xFF333333) : const Color(0xFFE0E0E0),
      onMedia: Colors.white,
      onMediaMuted: const Color(0xB3FFFFFF),
      mediaBackground: Colors.black,
      scrim: const Color(0x8A000000),
      shade: const Color(0x1F000000),
      matte: const Color(0xFF333333),
    );
  }

  static final light = Palette.of(Brightness.light);
  static final dark = Palette.of(Brightness.dark);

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
    success,
    matte,
    onMediaMuted,
    mediaBackground,
    shade,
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
    success: c[12],
    matte: c[13],
    onMediaMuted: c[14],
    mediaBackground: c[15],
    shade: c[16],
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
