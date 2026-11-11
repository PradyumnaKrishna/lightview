// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';

/// Guards the wording rule: text used in one file is a literal where it is shown,
/// and an area's strings class keeps only text shared by several files, plus the helpers that compute text.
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
      final code = _code(text);
      for (final name in constPattern.allMatches(text).map((m) => m.group(1)!)) {
        final qualified = RegExp('\\b$owner\\.$name\\b');
        // A constant a helper in its class builds on stays. Only a bare reference counts: not its own
        // declaration, a member of something else, or a parameter or local of that name (which shadows it).
        final declared = RegExp(
          '(?<!\\b(?:const|return|await|case|in|is|as|else|yield|throw)\\s+)(?<=[\\w>?\\]]\\s+)$name\\b',
        );
        final references = RegExp('(?<![.\\w])$name\\b(?!\\s*:)').allMatches(code).length;
        final usedByHelper = !code.contains(declared) && references > 1;
        // Files, not uses: a constant used twice in one widget is still that widget's own text.
        final files = sources.values.where((s) => qualified.hasMatch(_code(s))).length;
        if (!usedByHelper && files < 2) offenders.add('$owner.$name (${files == 1 ? '1 file' : '$files files'})');
      }
    }
    expect(
      offenders,
      isEmpty,
      reason:
          'Wording is written where it is shown: inline text used in one file as a literal where it is shown, '
          'and delete unused constants. A strings class keeps only text shared by several files and helpers that '
          'compute text.',
    );
  });
}

/// [source] with its comments and the text of its string literals blanked out, keeping the code of their
/// interpolations (in parentheses, so they read as expressions), so only real identifiers remain to be matched.
String _code(String source) {
  final out = StringBuffer();
  var i = 0;
  String at(int j) => j < source.length ? source[j] : '';

  // Copies code until the end, or until an unmatched `}` closes an interpolation (consumed).
  void code({required bool interpolation}) {
    var depth = 0;
    while (i < source.length) {
      final c = source[i];
      if (c == '/' && at(i + 1) == '/') {
        while (i < source.length && source[i] != '\n') {
          i++;
        }
      } else if (c == '/' && at(i + 1) == '*') {
        final end = source.indexOf('*/', i + 2);
        i = end < 0 ? source.length : end + 2;
        out.write(' ');
      } else if (c == "'" || c == '"' || (c == 'r' && (at(i + 1) == "'" || at(i + 1) == '"') && !_word(at(i - 1)))) {
        final raw = c == 'r';
        if (raw) i++;
        final quote = source[i];
        final triple = at(i + 1) == quote && at(i + 2) == quote;
        final close = triple ? quote * 3 : quote;
        i += close.length;
        out.write('""');
        while (i < source.length && !source.startsWith(close, i)) {
          if (!raw && source[i] == r'\') {
            i += 2;
          } else if (!raw && source[i] == r'$' && at(i + 1) == '{') {
            i += 2;
            out.write('(');
            code(interpolation: true);
            out.write(')');
          } else if (!raw && source[i] == r'$') {
            out.write('(');
            i++;
            while (i < source.length && _word(source[i])) {
              out.write(source[i++]);
            }
            out.write(')');
          } else {
            i++;
          }
        }
        i += close.length;
      } else {
        if (c == '{') depth++;
        if (c == '}' && depth-- == 0 && interpolation) {
          i++;
          return;
        }
        out.write(c);
        i++;
      }
    }
  }

  code(interpolation: false);
  return out.toString();
}

bool _word(String c) => c.isNotEmpty && RegExp(r'\w').hasMatch(c);
