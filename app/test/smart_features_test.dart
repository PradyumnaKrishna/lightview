// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:go_router/go_router.dart';
import 'package:light_view/domain/models/smart_features.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/infrastructure/engine/fake_smart_features.dart';
import 'package:light_view/presentation/smart_features/smart_feature_page.dart';
import 'package:light_view/routing/routes.dart';

import 'pump_app.dart';

void main() {
  late FakeSmartFeatures features;

  Future<void> tap(WidgetTester tester, Finder finder) async {
    await tester.ensureVisible(finder);
    await tester.pumpAndSettle();
    await tester.tap(finder);
    await tester.pumpAndSettle();
  }

  Finder inDialog(String text) => find.descendant(of: find.byType(AlertDialog), matching: find.text(text));

  Finder row(String title) => find.widgetWithText(ListTile, title);

  Finder turnOnIn(String title) => find.descendant(of: row(title), matching: find.text('Turn on'));

  Finder licence() =>
      find.descendant(of: find.byType(AlertDialog), matching: find.textContaining('non-commercial research purposes'));

  Future<void> openSmartFeatures(WidgetTester tester, {Duration stepTime = Duration.zero, bool offered = true}) async {
    features = FakeSmartFeatures(stepTime: stepTime, offered: offered);
    final engine = FakeEngine(itemCount: 200, smartFeatures: features);
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Settings'));
    await tester.scrollUntilVisible(row('Smart features'), 300, scrollable: find.byType(Scrollable).last);
    await tap(tester, row('Smart features'));
  }

  FeatureState stateOf(Feature f) => features.now.firstWhere((x) => x.feature == f).state;

  SmartFeature people() => features.now.firstWhere((x) => x.feature == Feature.people);

  Future<void> openPeople(WidgetTester tester) async {
    await tap(tester, turnOnIn('People'));
    await tap(tester, inDialog('Accept and download'));
    await tester.pump(const Duration(seconds: 6));
    await tester.pumpAndSettle();
    await tap(tester, row('People'));
  }

  Future<void> chooseMostAccurate(WidgetTester tester) async {
    await tester.ensureVisible(find.text('Most accurate'));
    await tester.tap(find.text('Most accurate'));
    await tester.pump();
  }

  testWidgets('Turn on from People while it is off leads to where People turns on', (tester) async {
    features = FakeSmartFeatures();
    final engine = FakeEngine(itemCount: 200, smartFeatures: features);
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
    unawaited(GoRouter.of(tester.element(find.byType(Navigator).first)).push(Routes.people));
    await tester.pumpAndSettle();

    await tap(tester, find.text('Turn on'));
    await tap(tester, turnOnIn('People'));

    expect(licence(), findsOneWidget);
  });

  testWidgets('an off feature\'s own page offers Turn on, not Remove', (tester) async {
    features = FakeSmartFeatures(stepTime: Duration.zero);
    await pumpApp(tester, FakeEngine(itemCount: 200, smartFeatures: features));
    await tester.pumpAndSettle();
    unawaited(GoRouter.of(tester.element(find.byType(Navigator).first)).push(Routes.smartFeature(Feature.photoSearch)));
    await tester.pumpAndSettle();

    expect(row('Remove Photo search'), findsNothing);
    await tap(tester, find.text('Turn on'));
    await tap(tester, inDialog('Download'));

    expect(stateOf(Feature.photoSearch), isA<FeatureOn>());
  });

  testWidgets('People asks for its licence before anything is downloaded, in the one dialog', (tester) async {
    await openSmartFeatures(tester);

    await tap(tester, turnOnIn('People'));
    expect(licence(), findsOneWidget);
    await tap(tester, inDialog('Cancel'));
    expect(stateOf(Feature.people), isA<FeatureOff>());

    await tap(tester, turnOnIn('People'));
    await tap(tester, inDialog('Accept and download'));

    expect(stateOf(Feature.people), isA<FeatureOn>());
    expect(find.text('People is on'), findsOneWidget);
  });

  testWidgets('the licence dialog scrolls at large text on a small phone, keeping its buttons', (tester) async {
    await openSmartFeatures(tester);
    tester.view
      ..devicePixelRatio = 1
      ..physicalSize = const Size(360, 640);
    tester.platformDispatcher.textScaleFactorTestValue = 2;
    addTearDown(tester.view.reset);
    addTearDown(tester.platformDispatcher.clearTextScaleFactorTestValue);
    await tester.pumpAndSettle();

    await tap(tester, turnOnIn('People'));

    expect(tester.takeException(), isNull);
    expect(inDialog('Accept and download').hitTestable(), findsOneWidget);
  });

  testWidgets('Remove asks first, then turns the feature off', (tester) async {
    await openSmartFeatures(tester);
    await tap(tester, turnOnIn('People'));
    await tap(tester, inDialog('Accept and download'));

    await tap(tester, row('People'));
    await tap(tester, row('Remove People'));
    expect(stateOf(Feature.people), isA<FeatureOn>());
    await tap(tester, inDialog('Remove'));

    expect(stateOf(Feature.people), isA<FeatureOff>());
  });

  testWidgets('Photo search downloads without a licence to accept, shows its progress, and Remove turns it off', (
    tester,
  ) async {
    await openSmartFeatures(tester, stepTime: const Duration(seconds: 1));

    await tap(tester, turnOnIn('Photo search'));
    await tester.tap(inDialog('Download'));
    await tester.pump(const Duration(seconds: 1));
    expect(find.text('Downloading Photo search'), findsOneWidget);
    await tester.pump(const Duration(seconds: 6));
    await tester.pumpAndSettle();
    expect(stateOf(Feature.photoSearch), isA<FeatureOn>());

    await tap(tester, row('Photo search'));
    await tap(tester, row('Remove Photo search'));
    await tap(tester, inDialog('Remove'));

    expect(stateOf(Feature.photoSearch), isA<FeatureOff>());
  });

  testWidgets('Photo search\'s page credits every model it downloads', (tester) async {
    await openSmartFeatures(tester);
    await tap(tester, turnOnIn('Photo search'));
    await tap(tester, inDialog('Download'));
    await tap(tester, row('Photo search'));

    expect(find.textContaining('litert-community'), findsOneWidget);
    expect(find.textContaining('onnx-community'), findsOneWidget);
  });

  testWidgets('a failed download says why and offers Try again', (tester) async {
    await openSmartFeatures(tester);
    features.failNext = DownloadFailure.noSpace;

    await tap(tester, turnOnIn('People'));
    await tap(tester, inDialog('Accept and download'));
    expect(find.textContaining('Not enough space'), findsOneWidget);

    await tap(tester, inDialog('Try again'));
    expect(stateOf(Feature.people), isA<FeatureOn>());
  });

  testWidgets('a det_2.5g that fails to download leaves People on, and its Models row fetches it', (tester) async {
    await openSmartFeatures(tester);
    features.failAddOnNext = DownloadFailure.unreachable;

    await tap(tester, turnOnIn('People'));
    await tap(tester, inDialog('Accept and download'));
    expect(stateOf(Feature.people), isA<FeatureOn>());
    expect(people().missingBytes, greaterThan(0));

    await tap(tester, inDialog('Cancel'));
    await tap(tester, row('People'));
    // Until the toast that People is on goes, it covers the row.
    await tester.pump(const Duration(seconds: 4));
    await tap(tester, row('Models'));

    expect(people().missingBytes, 0);
  });

  testWidgets('choosing Most accurate downloads it, then People switches', (tester) async {
    await openSmartFeatures(tester);
    await openPeople(tester);

    await chooseMostAccurate(tester);
    await tester.pumpAndSettle();

    expect(people().mode, PeopleMode.mostAccurate);
    expect(people().modeChange, isA<ModeSwitching>());
  });

  testWidgets('Cancel stops Most accurate\'s download and People stays Standard', (tester) async {
    await openSmartFeatures(tester, stepTime: const Duration(seconds: 1));
    await openPeople(tester);

    await chooseMostAccurate(tester);
    expect(people().modeChange, isA<ModeDownloading>());
    await tester.tap(find.text('Cancel'));
    await tester.pump(const Duration(seconds: 1));
    await tester.pumpAndSettle();

    expect(people().mode, PeopleMode.standard);
    expect(people().modeChange, isNull);
  });

  testWidgets('a failed Most accurate download shows why and People stays Standard', (tester) async {
    await openSmartFeatures(tester);
    await openPeople(tester);
    features.failNext = DownloadFailure.noSpace;

    await chooseMostAccurate(tester);
    await tester.pumpAndSettle();

    expect(people().mode, PeopleMode.standard);
    expect(people().modeChange, isA<ModeFailed>());
  });

  testWidgets('Accuracy is hidden where Most accurate isn\'t offered', (tester) async {
    await openSmartFeatures(tester, offered: false);
    await openPeople(tester);

    expect(find.text('Most accurate'), findsNothing);
  });

  testWidgets('Standard, picked while switching to Most accurate, switches back', (tester) async {
    await openSmartFeatures(tester);
    await openPeople(tester);
    await chooseMostAccurate(tester);
    await tester.pumpAndSettle();
    expect(people().mode, PeopleMode.mostAccurate);

    await tap(tester, find.text('Standard'));

    expect(people().mode, PeopleMode.standard);
    expect(people().modeChange, isNull);
  });

  test('analysis time rounds to the hour under 10, to 5 above, and is none under an hour', () {
    const hour = Duration.secondsPerHour;
    expect(analysisHours(hour ~/ 2), isNull);
    expect(analysisHours(hour * 7 + hour ~/ 3), 7);
    expect(analysisHours(hour * 13), 15);
    expect(analysisHours(hour * 52), 50);
  });
}
