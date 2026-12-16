// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/models/drive_folders.dart';
import 'package:light_view/infrastructure/engine/clients.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/ui/components/media_tile.dart';

import 'pump_app.dart';

void main() {
  Future<FakeEngine> open(WidgetTester tester, {AuthOutcome auth = AuthOutcome.passed}) async {
    final engine = FakeEngine(itemCount: 2000, auth: auth);
    await pumpApp(tester, engine);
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

  testWidgets('with only the phone\'s photos, Library offers the Trash and no Archive', (tester) async {
    final engine = FakeEngine(itemCount: 30)..putOnPhone(30);
    await engine.removeFolder(1, fromLibrary: true);
    await engine.addPhone();
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
    await tap(tester, find.bySemanticsLabel('Library'));

    expect(find.text('Trash'), findsOneWidget);
    expect(find.text('Archive'), findsNothing);
  });

  testWidgets('when the folders can\'t be read, Library offers both the Archive and the Trash', (tester) async {
    await pumpApp(tester, _FoldersFail(itemCount: 30));
    await tester.pumpAndSettle();
    await tap(tester, find.bySemanticsLabel('Library'));

    expect(find.text('Archive'), findsOneWidget);
    expect(find.text('Trash'), findsOneWidget);
  });
}

class _FoldersFail extends FakeEngine {
  _FoldersFail({required super.itemCount});

  @override
  Future<List<LibraryFolder>> libraryFolders() async => throw StateError('host failed');
}
