// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

/// Guards the wording rule: single-use text is a literal in its widget, and an
/// area's strings class keeps only text shared by several places, plus the helpers that compute text.
void main() {
  test('every strings constant is shared or used by a helper', () {
    final sources = {
      for (final f in Directory('lib').listSync(recursive: true).whereType<File>())
        if (f.path.endsWith('.dart') && !f.path.endsWith('.g.dart')) f.path: f.readAsStringSync(),
    };
    final classPattern = RegExp(r'class (\w+Strings)\b');
    final constPattern = RegExp(r'static const (?:\w+ )?(\w+)\s*=');
    final offenders = <String>[];
    for (final MapEntry(key: path, value: text) in sources.entries) {
      if (!path.endsWith('_strings.dart')) continue;
      final owner = classPattern.firstMatch(text)?.group(1);
      if (owner == null) continue;
      for (final name in constPattern.allMatches(text).map((m) => m.group(1)!)) {
        final qualified = RegExp('\\b$owner\\.$name\\b');
        // A constant a helper in its class builds on stays; the declaration itself isn't a use.
        final usedByHelper = RegExp('(?<![.\\w])$name\\b').allMatches(text).length > 1;
        final uses = sources.values.fold(0, (n, s) => n + qualified.allMatches(s).length);
        if (!usedByHelper && uses < 2) offenders.add('$owner.$name ($uses use${uses == 1 ? '' : 's'})');
      }
    }
    expect(
      offenders,
      isEmpty,
      reason:
          'Wording is written where it is shown: inline single-use text as a literal in its widget and delete '
          'unused constants. A strings class keeps only text shared by several places and helpers that compute '
          'text.',
    );
  });
}
