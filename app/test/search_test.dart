// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/main.dart';
import 'package:light_view/providers/engine_providers.dart';
import 'package:light_view/ui/components/media_tile.dart';

void main() {
  Future<void> openSearch(WidgetTester tester) async {
    await tester.pumpWidget(
      ProviderScope(
        overrides: [engineProvider.overrideWithValue(FakeEngine(itemCount: 2000))],
        child: const LightViewApp(),
      ),
    );
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('Search'));
    await tester.pumpAndSettle();
  }

  testWidgets('a search shows what matches every word, or says nothing does', (tester) async {
    await openSearch(tester);
    expect(find.text('Recently taken'), findsOneWidget);

    await tester.enterText(find.byType(TextField), 'panaji');
    await tester.testTextInput.receiveAction(TextInputAction.search);
    await tester.pumpAndSettle();
    expect(find.textContaining('result'), findsOneWidget);
    expect(find.byType(MediaTile), findsWidgets);

    await tester.enterText(find.byType(TextField), 'panaji nowhere');
    await tester.testTextInput.receiveAction(TextInputAction.search);
    await tester.pumpAndSettle();
    expect(find.text('Nothing matches'), findsOneWidget);
  });

  testWidgets('a filter narrows the search and clears back to the quick links', (tester) async {
    await openSearch(tester);
    await tester.tap(find.text('Place'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Panaji'));
    await tester.pumpAndSettle();
    expect(find.text('Panaji'), findsOneWidget, reason: 'the chip names the place');
    expect(find.byType(MediaTile), findsWidgets);

    // The chip's ✕ clears it.
    await tester.tap(find.byTooltip('Delete'));
    await tester.pumpAndSettle();
    expect(find.text('Recently taken'), findsOneWidget);
  });
}
