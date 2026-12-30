// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/ui/components/sheet.dart';
import 'package:light_view/ui/palette.dart';
import 'package:light_view/ui/theme.dart';

void main() {
  testWidgets('an open sheet follows the phone from light to dark', (tester) async {
    addTearDown(tester.platformDispatcher.clearPlatformBrightnessTestValue);
    await tester.pumpWidget(
      MaterialApp(
        theme: appTheme(Brightness.light),
        darkTheme: appTheme(Brightness.dark),
        home: Builder(
          builder: (context) => TextButton(
            onPressed: () => showSheet<void>(context, builder: (_) => const SizedBox(height: 100)),
            child: const Text('Open'),
          ),
        ),
      ),
    );
    await tester.tap(find.text('Open'));
    await tester.pumpAndSettle();
    Color? background() => tester
        .widget<Material>(find.descendant(of: find.byType(BottomSheet), matching: find.byType(Material)).first)
        .color;
    expect(background(), Palette.light.surface);

    tester.platformDispatcher.platformBrightnessTestValue = Brightness.dark;
    await tester.pumpAndSettle();
    expect(background(), Palette.dark.surface);
  });
}
