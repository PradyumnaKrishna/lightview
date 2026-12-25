// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/models/drive_folders.dart';
import 'package:light_view/domain/models/library_day.dart';
import 'package:light_view/domain/models/mark.dart';
import 'package:light_view/domain/models/scope.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/presentation/pages/kit/kit_page.dart';
import 'package:light_view/presentation/pages/library_page.dart';
import 'package:light_view/presentation/pages/photos_page.dart';
import 'package:light_view/presentation/settings/settings_page.dart';
import 'package:light_view/presentation/viewer/viewer_page.dart';
import 'package:light_view/ui/components/media_tile.dart';

import 'pump_app.dart';

void main() {
  Future<void> tapTab(WidgetTester tester, String label) async {
    await tester.tap(find.bySemanticsLabel(label));
    await tester.pumpAndSettle();
  }

  testWidgets('the nav pill switches tabs, and each tab keeps its state', (tester) async {
    await pumpApp(tester, FakeEngine());
    await tester.pumpAndSettle();
    expect(find.byType(PhotosPage), findsOneWidget);

    await tapTab(tester, 'Library');
    expect(find.byType(LibraryPage), findsOneWidget);

    await tester.scrollUntilVisible(find.text('Components'), 200);
    await tester.tap(find.text('Components'));
    await tester.pumpAndSettle();
    expect(find.byType(KitPage), findsOneWidget);
    await tester.pageBack();
    await tester.pumpAndSettle();

    await tapTab(tester, 'Photos');
    expect(find.byType(PhotosPage), findsOneWidget);
    expect(find.byType(LibraryPage, skipOffstage: false), findsOneWidget, reason: 'the Library tab keeps its state');
  });

  testWidgets('a page opens at once, and its content comes in', (tester) async {
    await pumpApp(tester, FakeEngine(itemCount: 2000));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Library'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Settings'));
    await tester.pump();
    await tester.pump();
    double shown(Finder of) => tester
        .widgetList<Opacity>(find.ancestor(of: of, matching: find.byType(Opacity)))
        .fold(1, (all, o) => all * o.opacity);
    final row = find.text('Data and battery');
    expect(tester.getTopLeft(find.byType(SettingsPage)), Offset.zero);
    expect(shown(find.byType(BackButton)), 1);
    expect(shown(row), lessThan(1));

    await tester.pumpAndSettle();
    expect(shown(row), 1);
  });

  testWidgets('the timeline shows from the catalog without waiting for the library folders', (tester) async {
    await pumpApp(tester, _FoldersNeverAnswer());
    await tester.pumpAndSettle();
    expect(find.byType(MediaTile), findsWidgets);
  });
  testWidgets('the newest items show before all the timeline days are known', (tester) async {
    await pumpApp(tester, _AllDaysNeverAnswer());
    await tester.pumpAndSettle();
    expect(find.byType(MediaTile), findsWidgets);
  });

  testWidgets('a change among the newest photos shows before every day has been read again', (tester) async {
    final engine = _AllDaysAnswerOnce();
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
    final day = (await engine.newestDays(1)).first.day;
    final newest = (await engine.itemsBetween(timelineScope, day, day.add(const Duration(days: 1)))).first;
    Finder tile() => find.byWidgetPredicate((w) => w is MediaTile && w.heroTag == ViewerPage.heroTag(newest.id));
    expect(tile(), findsOneWidget);

    await engine.setMark({newest.id}, Mark.archived, on: true);
    await tester.pumpAndSettle();

    expect(tile(), findsNothing);
    expect(find.byType(MediaTile), findsWidgets);
  });

  testWidgets('a change made between the first screen and every day shows', (tester) async {
    final engine = _AllDaysHeld();
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
    final day = (await engine.newestDays(1)).first.day;
    final newest = (await engine.itemsBetween(timelineScope, day, day.add(const Duration(days: 1)))).first;
    Finder tile() => find.byWidgetPredicate((w) => w is MediaTile && w.heroTag == ViewerPage.heroTag(newest.id));
    expect(tile(), findsOneWidget);

    await engine.setMark({newest.id}, Mark.archived, on: true);
    engine.hold.complete();
    await tester.pumpAndSettle();

    expect(tile(), findsNothing);
    expect(find.byType(MediaTile), findsWidgets);
  });

  testWidgets('signed out of Drive, a library of only the phone\'s photos asks for no sign-in', (tester) async {
    await pumpApp(tester, _PhoneOnly());
    await tester.pumpAndSettle();
    expect(find.byType(MediaTile), findsWidgets);
    expect(find.textContaining('Signed out of Drive'), findsNothing);
  });
}

class _AllDaysNeverAnswer extends FakeEngine {
  @override
  Future<List<LibraryDay>> days(LibraryScope scope) =>
      scope == timelineScope ? Completer<List<LibraryDay>>().future : super.days(scope);
}

class _AllDaysAnswerOnce extends FakeEngine {
  bool _answered = false;

  @override
  Future<List<LibraryDay>> days(LibraryScope scope) {
    if (scope != timelineScope) return super.days(scope);
    if (_answered) return Completer<List<LibraryDay>>().future;
    _answered = true;
    return super.days(scope);
  }
}

class _AllDaysHeld extends FakeEngine {
  final hold = Completer<void>();

  @override
  Future<List<LibraryDay>> days(LibraryScope scope) async {
    if (scope == timelineScope) await hold.future;
    return super.days(scope);
  }
}

class _FoldersNeverAnswer extends FakeEngine {
  @override
  Future<List<LibraryFolder>> libraryFolders() => Completer<List<LibraryFolder>>().future;
}

class _PhoneOnly extends FakeEngine {
  _PhoneOnly() : super(signedIn: false) {
    unawaited(addPhone());
  }

  @override
  Future<List<LibraryFolder>> libraryFolders() async => (await super.libraryFolders()).where((f) => f.onPhone).toList();
}
