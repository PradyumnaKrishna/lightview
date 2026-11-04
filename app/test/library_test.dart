// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/models/scope.dart';
import 'package:light_view/infrastructure/engine/engine_client.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/main.dart';
import 'package:light_view/presentation/timeline/timeline_view.dart';
import 'package:light_view/providers/engine_providers.dart';
import 'package:light_view/ui/components/media_tile.dart';

void main() {
  Future<FakeEngine> open(WidgetTester tester, {AuthOutcome auth = AuthOutcome.passed}) async {
    final engine = FakeEngine(itemCount: 2000, auth: auth);
    await tester.pumpWidget(
      ProviderScope(overrides: [engineProvider.overrideWithValue(engine)], child: const LightViewApp()),
    );
    await tester.pumpAndSettle();
    return engine;
  }

  Future<void> tap(WidgetTester tester, Finder finder) async {
    await tester.ensureVisible(finder);
    await tester.pumpAndSettle();
    await tester.tap(finder);
    await tester.pumpAndSettle();
  }

  testWidgets('Hidden shows its items only after the credential', (tester) async {
    final engine = await open(tester, auth: AuthOutcome.failed);
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Hidden'));
    expect(find.byType(MediaTile), findsNothing);
    expect(engine.secureScreen, isTrue, reason: 'blocked even before unlocking');

    engine.auth = AuthOutcome.passed;
    await tap(tester, find.text('Unlock'));
    expect(tester.widget<TimelineView>(find.byType(TimelineView).last).scope, hiddenScope);
    expect(find.byType(MediaTile), findsWidgets);

    // Back from the background, from the viewer: locked again.
    engine.auth = AuthOutcome.failed;
    await tap(tester, find.byType(MediaTile).first);
    for (final state in [AppLifecycleState.inactive, AppLifecycleState.hidden, AppLifecycleState.inactive]) {
      tester.binding.handleAppLifecycleStateChanged(state);
    }
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.resumed);
    await tester.pumpAndSettle();
    expect(find.text('Unlock'), findsOneWidget);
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
  });

  testWidgets('folders open down to the photos they hold', (tester) async {
    await open(tester);
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Folders'));
    expect(find.byType(MediaTile), findsNothing, reason: 'the library folder holds only years');

    await tap(tester, find.byIcon(Icons.folder_outlined).first);
    await tap(tester, find.byIcon(Icons.folder_outlined).first);
    final folder = tester.widget<TimelineView>(find.byType(TimelineView).last).scope;
    expect(folder.kind, ScopeKind.folder);
    expect(folder.key, contains('/'), reason: 'a month folder, below its year');
    expect(find.byType(MediaTile), findsWidgets);
  });
}
