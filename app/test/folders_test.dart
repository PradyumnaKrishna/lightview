// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/main.dart';
import 'package:light_view/providers/engine_providers.dart';
import 'package:light_view/ui/components/media_tile.dart';

void main() {
  late FakeEngine engine;

  Future<void> start(WidgetTester tester, FakeEngine fake) async {
    engine = fake;
    await tester.pumpWidget(
      ProviderScope(overrides: [engineProvider.overrideWithValue(engine)], child: const LightViewApp()),
    );
    await tester.pumpAndSettle();
  }

  Future<void> tap(WidgetTester tester, Finder finder) async {
    await tester.ensureVisible(finder);
    await tester.pumpAndSettle();
    await tester.tap(finder);
    await tester.pumpAndSettle();
  }

  testWidgets('a first run goes from Sign in to adding a folder', (tester) async {
    await start(tester, FakeEngine(itemCount: 0, signedIn: false));
    await tap(tester, find.text('Sign in'));
    await tap(tester, find.text('Add a folder'));
    await tap(tester, find.text('Library'));
    await tap(tester, find.text('Add this folder'));

    expect((await engine.libraryFolders()).map((f) => f.name), ['Library']);
    expect(find.text('Added. Finding your photos…'), findsOneWidget);
  });

  testWidgets('a crypt remote asks for rclone.conf once, then browses its folder', (tester) async {
    await start(tester, FakeEngine(itemCount: 0));
    await tap(tester, find.text('Add a folder'));
    await tap(tester, find.text('Encrypted (rclone)'));
    await tap(tester, find.text('Import rclone.conf').last);
    expect(find.text('2024'), findsOneWidget);
    expect(find.text('Use whole remote'), findsOneWidget);

    // Kept: switching away and back browses at once.
    await tap(tester, find.text('A Drive folder'));
    await tap(tester, find.text('Encrypted (rclone)'));
    expect(find.text('Import rclone.conf'), findsNothing);
    expect(find.text('2024'), findsOneWidget);
  });

  testWidgets('signed out, the library stays on the phone under a banner', (tester) async {
    await start(tester, FakeEngine(itemCount: 2000, signedIn: false));
    expect(find.textContaining('Signed out of Drive'), findsOneWidget);
    expect(find.byType(MediaTile), findsWidgets);
  });

  testWidgets('removing a folder asks first, then takes it off the phone', (tester) async {
    await start(tester, FakeEngine(itemCount: 2000));
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Cloud folders'));
    await tap(tester, find.byIcon(Icons.more_vert));
    await tap(tester, find.text('Remove'));
    expect(await engine.libraryFolders(), isNotEmpty, reason: 'nothing changes before the user agrees');

    await tap(tester, find.widgetWithText(FilledButton, 'Remove'));
    expect(await engine.libraryFolders(), isEmpty);
  });
}
