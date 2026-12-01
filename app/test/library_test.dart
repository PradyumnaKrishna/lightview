// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/infrastructure/engine/clients.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/main.dart';
import 'package:light_view/ui/components/media_tile.dart';

void main() {
  Future<FakeEngine> open(WidgetTester tester, {AuthOutcome auth = AuthOutcome.passed}) async {
    final engine = FakeEngine(itemCount: 2000, auth: auth);
    await tester.pumpWidget(ProviderScope(overrides: engine.overrides, child: const LightViewApp()));
    await tester.pumpAndSettle();
    return engine;
  }

  Future<void> tap(WidgetTester tester, Finder finder) async {
    await tester.ensureVisible(finder);
    await tester.pumpAndSettle();
    await tester.tap(finder);
    await tester.pumpAndSettle();
  }

  Future<FakeEngine> unlockHidden(WidgetTester tester) async {
    final engine = await open(tester, auth: AuthOutcome.failed);
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Hidden'));
    expect(find.byType(MediaTile), findsNothing);
    expect(engine.secureScreen, isTrue, reason: 'blocked even before unlocking');

    engine.auth = AuthOutcome.passed;
    await tap(tester, find.text('Unlock'));
    return engine;
  }

  testWidgets('Hidden shows its items only after the credential, on a secure screen throughout', (tester) async {
    final engine = await unlockHidden(tester);
    final id = (tester.widget<MediaTile>(find.byType(MediaTile).hitTestable().first).heroTag! as String).substring(
      'item:'.length,
    );
    expect((await engine.open(id, fetch: false)).details!.isHidden, isTrue);
  });

  testWidgets('back from the background, Hidden locks again', (tester) async {
    final engine = await unlockHidden(tester);
    engine.auth = AuthOutcome.failed;
    await tap(tester, find.byType(MediaTile).first);
    for (final state in [AppLifecycleState.inactive, AppLifecycleState.hidden, AppLifecycleState.inactive]) {
      tester.binding.handleAppLifecycleStateChanged(state);
    }
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pumpAndSettle();
    expect(find.byType(MediaTile), findsNothing);

    await tester.pageBack();
    await tester.pumpAndSettle();
    expect(engine.secureScreen, isFalse);
  });

  testWidgets('with no screen lock on the phone, Hidden opens without asking', (tester) async {
    await open(tester, auth: AuthOutcome.unavailable);
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Hidden'));
    expect(find.byType(MediaTile), findsWidgets);
  });

  // Skipped while albums are parked: no tile on the Library tab opens them.
  testWidgets('a new album comes first, and a deleted one goes', (tester) async {
    await open(tester);
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Albums'));
    await tap(tester, find.text('New album'));
    await tester.enterText(find.byType(TextField), 'Trip');
    await tap(tester, find.text('Create'));
    final trip = tester.getTopLeft(find.text('Trip'));
    final goa = tester.getTopLeft(find.text('Goa'));
    expect(trip.dy < goa.dy || (trip.dy == goa.dy && trip.dx < goa.dx), isTrue, reason: 'the new album comes first');

    await tap(tester, find.text('Trip'));
    await tap(tester, find.byIcon(Icons.more_vert));
    await tap(tester, find.text('Delete album'));
    await tap(tester, find.text('Delete'));
    expect(find.text('Trip'), findsNothing);
    expect(find.text('Goa'), findsOneWidget);
  }, skip: true);
}
