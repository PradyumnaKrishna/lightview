// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';

import 'palette.dart';

@immutable
class TextStyles {
  const TextStyles._(this._text, this._palette);

  final TextTheme _text;
  final Palette _palette;

  TextStyle get muted => TextStyle(color: _palette.muted);

  TextStyle get danger => TextStyle(color: _palette.danger);

  TextStyle get onMedia => TextStyle(color: _palette.onMedia);

  TextStyle get strong => const TextStyle(fontWeight: FontWeight.w600);

  TextStyle? get figure => _text.headlineSmall?.merge(strong);

  TextStyle? get code => _text.titleLarge?.copyWith(fontFamily: 'monospace', letterSpacing: 1.5, height: 1.5);
}

extension TextStylesContext on BuildContext {
  TextStyles get textStyles => TextStyles._(Theme.of(this).textTheme, palette);
}
