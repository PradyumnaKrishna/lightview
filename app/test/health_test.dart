// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/models/health.dart';
import 'package:light_view/domain/models/sync.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/main.dart';
import 'package:light_view/presentation/health/health_strings.dart';
import 'package:light_view/presentation/settings/backup_page.dart';
import 'package:light_view/presentation/settings/backup_strings.dart';
import 'package:light_view/presentation/viewer/widgets/asset_page.dart';
import 'package:light_view/ui/components/list_row.dart';
import 'package:light_view/ui/components/status_card.dart';

void main() {
  late FakeEngine engine;

  Future<void> tap(WidgetTester tester, Finder finder) async {
    await tester.ensureVisible(finder);
    await tester.pumpAndSettle();
    await tester.tap(finder);
    await tester.pumpAndSettle();
  }

  Future<void> openHealth(WidgetTester tester, [FakeEngine? fake]) async {
    engine = fake ?? FakeEngine(itemCount: 2000);
    await tester.pumpWidget(ProviderScope(overrides: engine.overrides, child: const LightViewApp()));
    await tester.pumpAndSettle();
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Library health'));
  }

  testWidgets('missing files stay shown until the user hides them', (tester) async {
    await openHealth(tester);
    expect(engine.heldSweeps, isNotEmpty);

    await tap(tester, find.text('Review'));
    await tap(tester, find.text('Hide'));
    expect(engine.heldSweeps, isEmpty);
  });

  testWidgets('a file retried from its sheet leaves the group; the others stay', (tester) async {
    await openHealth(tester);
    final before = await engine.problems(ProblemGroup.waiting);
    expect(before.length, greaterThan(1));
    await tap(tester, find.text('Waiting to retry'));
    await tap(tester, find.text(before.first.name));
    await tap(tester, find.descendant(of: find.byType(BottomSheet), matching: find.text('Retry')));

    final after = await engine.problems(ProblemGroup.waiting);
    expect(after.map((f) => f.id), [for (final f in before.skip(1)) f.id]);
    expect(find.text(before.first.name), findsNothing);
  });

  testWidgets('Open in a problem file\'s sheet shows that file in the viewer', (tester) async {
    await openHealth(tester);
    final file = (await engine.problems(ProblemGroup.waiting)).first;
    await tap(tester, find.text('Waiting to retry'));
    await tap(tester, find.text(file.name));
    await tap(tester, find.text('Open'));

    expect(find.byWidgetPredicate((w) => w is AssetPage && w.item.id == file.id), findsOneWidget);
  });

  testWidgets('work paused for storage needs the user, with what the check found', (tester) async {
    const paused = StorageFacts(freeBytes: 300000000, floorBytes: 500000000, paused: true);
    await openHealth(
      tester,
      FakeEngine(itemCount: 200)
        ..checkStates[CheckKind.storage] = (severity: Severity.needsYou, facts: paused, action: null),
    );

    expect(find.widgetWithText(ListRow, HealthStrings.checkFacts(paused)!), findsOneWidget);
  });

  testWidgets('Share report shares the health summary with the diagnostics report', (tester) async {
    await openHealth(tester);
    await tap(tester, find.byTooltip('Share report'));

    expect(engine.sharedTexts.single, contains(await engine.diagnostics()));
  });

  testWidgets('a sync problem shows as a Library card that opens Backup', (tester) async {
    engine = FakeEngine(itemCount: 200)..choiceSync = const SyncStatus(on: true, problem: SyncProblem.noSpace);
    await tester.pumpWidget(ProviderScope(overrides: engine.overrides, child: const LightViewApp()));
    await tester.pumpAndSettle();
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.widgetWithText(StatusCard, BackupStrings.syncProblem(SyncProblem.noSpace)));

    expect(find.byType(BackupPage), findsOneWidget);
  });
}
