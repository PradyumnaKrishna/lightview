// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/models/smart_features.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/infrastructure/engine/fake_smart_features.dart';
import 'package:light_view/main.dart';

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

  /// Opens Settings › Smart features over a fake engine.
  Future<void> openSmartFeatures(WidgetTester tester) async {
    features = FakeSmartFeatures(stepTime: Duration.zero);
    // A small library: these pages show none of it.
    final engine = FakeEngine(itemCount: 200, smartFeatures: features);
    await tester.pumpWidget(ProviderScope(overrides: engine.overrides, child: const LightViewApp()));
    await tester.pumpAndSettle();
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Settings'));
    await tester.scrollUntilVisible(row('Smart features'), 300, scrollable: find.byType(Scrollable).last);
    await tap(tester, row('Smart features'));
  }

  FeatureState stateOf(Feature f) => features.now.firstWhere((x) => x.feature == f).state;

  testWidgets('People asks for its licence before anything is downloaded', (tester) async {
    await openSmartFeatures(tester);

    await tap(tester, row('People'));
    expect(inDialog('InsightFace\'s licence'), findsOneWidget);
    await tap(tester, inDialog('Cancel'));
    expect(stateOf(Feature.people), isA<FeatureOff>());

    await tap(tester, row('People'));
    await tap(tester, inDialog('Accept'));
    await tap(tester, inDialog('Download'));

    expect(stateOf(Feature.people), isA<FeatureOn>());
    expect(find.text('People is on'), findsOneWidget);
  });

  testWidgets('Remove asks first, then turns the feature off', (tester) async {
    await openSmartFeatures(tester);
    await tap(tester, row('Photo search'));
    await tap(tester, inDialog('Download'));

    await tap(tester, row('Photo search'));
    await tap(tester, row('Remove'));
    expect(stateOf(Feature.photoSearch), isA<FeatureOn>());
    await tap(tester, inDialog('Remove'));

    expect(stateOf(Feature.photoSearch), isA<FeatureOff>());
  });

  testWidgets('a failed download says why and offers Try again', (tester) async {
    await openSmartFeatures(tester);
    features.failNext = DownloadFailure.noSpace;

    await tap(tester, row('Photo search'));
    await tap(tester, inDialog('Download'));
    expect(find.textContaining('Not enough space'), findsOneWidget);

    await tap(tester, inDialog('Try again'));
    expect(stateOf(Feature.photoSearch), isA<FeatureOn>());
  });

  testWidgets('a det_2.5g that fails to download leaves People on and says why on its page', (tester) async {
    await openSmartFeatures(tester);
    features.failAddOnNext = DownloadFailure.unreachable;

    await tap(tester, row('People'));
    await tap(tester, inDialog('Accept'));
    await tap(tester, inDialog('Download'));
    expect(find.textContaining('Couldn\'t reach'), findsOneWidget);
    expect(stateOf(Feature.people), isA<FeatureOn>());

    await tap(tester, inDialog('Cancel'));
    await tap(tester, row('People'));
    expect(find.textContaining('Standard needs one more file'), findsOneWidget);
    expect(find.textContaining('Couldn\'t reach'), findsOneWidget);
  });
}
