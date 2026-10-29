// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/engine/engine_api.g.dart';
import 'package:light_view/library/activity_page.dart';

/// Serves one preview download in flight, half read.
class _ActivityApi extends EngineHostApi {
  @override
  Future<ActivityMessage> activity() async => ActivityMessage(
    inFlight: [
      WorkItemMessage(
        stage: WorkStage.preview,
        id: 'a',
        name: 'IMG_1.jpg',
        bytesRead: 2000000,
        totalBytes: 4000000,
        startedAtMillis: DateTime.now().millisecondsSinceEpoch,
        finishedAtMillis: null,
        outcome: null,
        detail: null,
      ),
    ],
    recent: [],
  );
}

void main() {
  testWidgets('a file in flight shows its bytes and progress', (tester) async {
    await tester.pumpWidget(
      MaterialApp(
        home: ActivityPage(api: _ActivityApi(), statusStream: const Stream.empty()),
      ),
    );
    await tester.pump();

    expect(find.textContaining('2.0 MB of 4.0 MB'), findsOneWidget);
    expect(tester.widget<LinearProgressIndicator>(find.byType(LinearProgressIndicator)).value, 0.5);

    // Stop the page's refresh timer before the test ends.
    await tester.pumpWidget(const SizedBox.shrink());
  });
}
