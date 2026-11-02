// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/engine/engine_api.g.dart';
import 'package:light_view/library/background_work.dart';

/// Battery optimisation applies until the user accepts Android's prompt.
class _FakeApi extends EngineHostApi {
  var exempt = false;
  var ignored = false;

  @override
  Future<ReliabilityMessage> reliability() async => ReliabilityMessage(
    checks: [HealthCheckMessage(kind: HealthKind.batteryExempt, ok: exempt, detail: '', ignored: ignored)],
    runs: [],
  );

  @override
  Future<void> setHealthIgnored(HealthKind kind, bool ignored) async => this.ignored = ignored;

  @override
  Future<BackgroundWorkState> allowBackgroundWork() async {
    exempt = true;
    return BackgroundWorkState.allowed;
  }
}

void main() {
  testWidgets('offers the exemption while battery optimisation applies, and goes once allowed', (tester) async {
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

  testWidgets('goes once ignored, though the check still fails', (tester) async {
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(body: BackgroundWorkCard(api: _FakeApi())),
      ),
    );
    await tester.pump();

    await tester.tap(find.text('Ignore'));
    await tester.pump();

    expect(find.text('Allow background work'), findsNothing);
  });
}
