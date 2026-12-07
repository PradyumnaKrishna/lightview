// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/models/library_status.dart';
import 'package:light_view/infrastructure/engine/clients.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';

import 'pump_app.dart';

void main() {
  testWidgets('Activity shows the backup work left while the engine reports it', (tester) async {
    final engine = FakeEngine(itemCount: 200);
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
    engine
      ..setStatus(
        const LibraryStatus(
          state: SyncState.upToDate,
          running: Stage.upload,
          stages: [(stage: Stage.upload, left: 9736, waiting: null)],
        ),
      )
      ..tapNotification(Destination.activity);
    await tester.pumpAndSettle();

    expect(find.text('Backing up details and previews · 9,736 left'), findsOneWidget);
  });

  testWidgets('a wait for a low battery says when Battery Saver set the level', (tester) async {
    final engine = FakeEngine(itemCount: 200);
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
    engine
      ..setStatus(
        const LibraryStatus(
          state: SyncState.upToDate,
          stages: [(stage: Stage.upload, left: 9736, waiting: StageWait.batterySaver)],
        ),
      )
      ..tapNotification(Destination.activity);
    await tester.pumpAndSettle();

    expect(find.text('Paused: Battery Saver is on'), findsOneWidget);
  });
}
