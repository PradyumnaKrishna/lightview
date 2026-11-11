// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/main.dart';
import 'package:light_view/ui/components/media_tile.dart';

void main() {
  late FakeEngine engine;

  Future<void> start(WidgetTester tester, FakeEngine fake) async {
    engine = fake;
    await tester.pumpWidget(ProviderScope(overrides: engine.overrides, child: const LightViewApp()));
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

  Future<void> openFolder(WidgetTester tester) async {
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Cloud'));
    await tap(tester, find.text('Library').last);
  }

  testWidgets('removing a folder asks first, then takes it off the phone', (tester) async {
    await start(tester, FakeEngine(itemCount: 2000));
    await openFolder(tester);
    await tester.scrollUntilVisible(find.text('Remove from this phone'), 200);
    await tap(tester, find.text('Remove from this phone'));
    expect(await engine.libraryFolders(), isNotEmpty, reason: 'nothing changes before the user agrees');

    await tap(tester, find.widgetWithText(FilledButton, 'Remove'));
    expect(await engine.libraryFolders(), isEmpty);
  });

  testWidgets('a renamed folder shows its new name', (tester) async {
    await start(tester, FakeEngine(itemCount: 2000));
    await openFolder(tester);
    await tap(tester, find.byTooltip('Rename'));
    await tester.enterText(find.byType(TextField), 'Photos');
    await tap(tester, find.widgetWithText(FilledButton, 'Rename'));

    expect(find.text('Photos'), findsOneWidget);
    await tap(tester, find.byTooltip('Back'));
    expect(find.text('Photos'), findsOneWidget, reason: 'Cloud folders shows it too');
  });

  Finder tick(String name) => find.descendant(of: find.widgetWithText(ListTile, name), matching: find.byType(Checkbox));

  testWidgets('unticking a folder hides it on this phone, ticking shows it again', (tester) async {
    await start(tester, FakeEngine(itemCount: 2000));
    await openFolder(tester);
    await tap(tester, tick('2026'));
    expect(engine.hiddenSubfolders[1], {'2026'});

    await tap(tester, tick('2026'));
    expect(engine.hiddenSubfolders[1], isEmpty);
  });

  testWidgets('a folder opens its own folders, and fills in part above a hidden one', (tester) async {
    await start(tester, FakeEngine(itemCount: 2000));
    await openFolder(tester);
    await tap(tester, find.text('2026'));
    final month = (await engine.subfolders(1, '2026')).first.name;
    await tap(tester, tick(month));
    expect(engine.hiddenSubfolders[1], {'2026/$month'});

    await tap(tester, find.byTooltip('Back'));
    expect(tester.widget<Checkbox>(tick('2026')).value, isNull, reason: 'shown, with a folder inside hidden');
  });
}
