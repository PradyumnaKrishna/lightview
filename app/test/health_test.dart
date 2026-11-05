// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/main.dart';
import 'package:light_view/providers/engine_providers.dart';

void main() {
  late FakeEngine engine;

  Future<void> tap(WidgetTester tester, Finder finder) async {
    await tester.ensureVisible(finder);
    await tester.pumpAndSettle();
    await tester.tap(finder);
    await tester.pumpAndSettle();
  }

  Future<void> openHealth(WidgetTester tester) async {
    engine = FakeEngine(itemCount: 2000);
    await tester.pumpWidget(
      ProviderScope(overrides: [engineProvider.overrideWithValue(engine)], child: const LightViewApp()),
    );
    await tester.pumpAndSettle();
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Library health'));
  }

  testWidgets('missing files stay shown until the user hides them', (tester) async {
    await openHealth(tester);
    final sweep = find.text('3 files not found in Library');
    expect(sweep, findsOneWidget);

    await tap(tester, find.text('Review'));
    await tap(tester, find.text('Hide'));
    expect(sweep, findsNothing);
    expect(engine.heldSweeps, isEmpty);
  });

  testWidgets('a file retried from its sheet leaves the group; the others stay', (tester) async {
    await openHealth(tester);
    await tap(tester, find.text('Waiting to retry'));
    final rows = find.byIcon(Icons.insert_drive_file_outlined);
    final before = tester.widgetList(rows).length;
    expect(before, greaterThan(1));

    await tap(tester, rows.first);
    await tap(tester, find.widgetWithText(FilledButton, 'Retry'));
    expect(tester.widgetList(rows).length, before - 1);
  });
}
