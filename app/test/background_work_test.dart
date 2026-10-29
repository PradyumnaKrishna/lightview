// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/engine/engine_api.g.dart';
import 'package:light_view/library/background_work.dart';

/// Battery optimisation applies until the user accepts Android's prompt.
class _FakeApi extends EngineHostApi {
  var state = BackgroundWorkState.limited;

  @override
  Future<BackgroundWorkState> backgroundWork() async => state;

  @override
  Future<BackgroundWorkState> allowBackgroundWork() async => state = BackgroundWorkState.allowed;
}

void main() {
  testWidgets('offers the exemption while background work is limited, and goes once allowed', (tester) async {
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(body: BackgroundWorkCard(api: _FakeApi())),
      ),
    );
    await tester.pump();
    final allow = find.text('Allow background work');
    expect(allow, findsOneWidget);

    await tester.tap(allow);
    await tester.pump();

    expect(allow, findsNothing);
  });
}
