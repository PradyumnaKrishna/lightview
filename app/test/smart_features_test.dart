// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:go_router/go_router.dart';
import 'package:light_view/domain/models/smart_features.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/infrastructure/engine/fake_smart_features.dart';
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

  Finder turnOnIn(String title) => row(title);

  Future<void> openSmartFeatures(WidgetTester tester, {Duration stepTime = Duration.zero}) async {
    features = FakeSmartFeatures(stepTime: stepTime);
    final engine = FakeEngine(itemCount: 200, smartFeatures: features);
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Settings'));
    await tester.scrollUntilVisible(row('Smart features'), 300, scrollable: find.byType(Scrollable).last);
    await tap(tester, row('Smart features'));
  }

  FeatureState stateOf(Feature f) => features.now.firstWhere((x) => x.feature == f).state;

  SmartFeature photoSearch() => features.now.firstWhere((x) => x.feature == Feature.photoSearch);

  testWidgets('Turn on from People while it is off leads to where People turns on', (tester) async {
    features = FakeSmartFeatures();
    final engine = FakeEngine(itemCount: 200, smartFeatures: features);
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
    unawaited(GoRouter.of(tester.element(find.byType(Navigator).first)).push(Routes.people));
    await tester.pumpAndSettle();

    await tap(tester, find.text('Turn on'));
    await tap(tester, turnOnIn('People'));

    expect(inDialog('Download'), findsOneWidget);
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

  testWidgets('People downloads after confirmation and Remove turns it off', (tester) async {
    await openSmartFeatures(tester);

    await tap(tester, turnOnIn('People'));
    await tap(tester, inDialog('Cancel'));
    expect(stateOf(Feature.people), isA<FeatureOff>());

    await tap(tester, turnOnIn('People'));
    await tap(tester, inDialog('Download'));
    expect(stateOf(Feature.people), isA<FeatureOn>());
    expect(find.text('People is on'), findsOneWidget);

    await tap(tester, row('People'));
    await tap(tester, row('Remove People'));
    expect(stateOf(Feature.people), isA<FeatureOn>());
    await tap(tester, inDialog('Remove'));

    expect(stateOf(Feature.people), isA<FeatureOff>());
  });

  testWidgets('the download dialog scrolls at large text on a small phone, keeping its buttons', (tester) async {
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
    expect(inDialog('Download').hitTestable(), findsOneWidget);
  });

  testWidgets('Photo search downloads, shows its progress, and Remove turns it off', (tester) async {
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
    await tap(tester, inDialog('Download'));
    expect(find.textContaining('Not enough space'), findsOneWidget);

    await tap(tester, inDialog('Try again'));
    expect(stateOf(Feature.people), isA<FeatureOn>());
  });

  testWidgets('a missing add-on leaves Photo search on, and its Models row fetches it', (tester) async {
    await openSmartFeatures(tester);
    features.failAddOnNext = DownloadFailure.unreachable;

    await tap(tester, turnOnIn('Photo search'));
    await tap(tester, inDialog('Download'));
    expect(stateOf(Feature.photoSearch), isA<FeatureOn>());
    expect(photoSearch().missingBytes, greaterThan(0));

    await tap(tester, inDialog('Cancel'));
    await tap(tester, row('Photo search'));
    // Until the toast that Photo search is on goes, it covers the row.
    await tester.pump(const Duration(seconds: 7));
    await tap(tester, row('Models'));

    expect(photoSearch().missingBytes, 0);
  });
}
