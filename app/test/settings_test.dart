// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:go_router/go_router.dart';
import 'package:light_view/domain/models/backup.dart';
import 'package:light_view/domain/models/library_status.dart';
import 'package:light_view/domain/models/outcome.dart';
import 'package:light_view/domain/models/settings.dart';
import 'package:light_view/domain/models/sync.dart';
import 'package:light_view/infrastructure/engine/clients.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/l10n/l10n.dart';
import 'package:light_view/presentation/settings/backup_page.dart';
import 'package:light_view/presentation/settings/settings_page.dart';
import 'package:light_view/routing/routes.dart';
import 'package:light_view/ui/components/state_view.dart';
import 'package:light_view/ui/format.dart';

import 'pump_app.dart';

void main() {
  late FakeEngine engine;
  final l10n = lookupAppLocalizations(const Locale('en'));

  Future<void> tap(WidgetTester tester, Finder finder) async {
    await tester.ensureVisible(finder);
    await tester.pumpAndSettle();
    await tester.tap(finder);
    await tester.pumpAndSettle();
  }

  Future<void> open(WidgetTester tester, String title) async {
    final row = find.widgetWithText(ListTile, title);
    await tester.scrollUntilVisible(row, 300, scrollable: find.byType(Scrollable).last);
    await tap(tester, row);
  }

  Future<void> openSettings(WidgetTester tester, List<String> pages, {SyncStatus sync = SyncStatus.off}) async {
    engine = FakeEngine(itemCount: 2000)..choiceSync = sync;
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Settings'));
    for (final page in pages) {
      await open(tester, page);
    }
  }

  /// Settings doesn't list it while sync is in beta.
  Future<void> openDevices(WidgetTester tester) async {
    unawaited(GoRouter.of(tester.element(find.byType(SettingsPage))).push(Routes.settingsDevices));
    await tester.pumpAndSettle();
  }

  const backupPages = ['Backup and sync'];

  Finder inDialog(String text) => find.descendant(of: find.byType(AlertDialog), matching: find.text(text));

  /// Answers the Backup question that turning on asks: Off.
  Future<void> keepAlsoBackUp(WidgetTester tester) => tap(tester, inDialog('Off'));
  const sameChoices = 'Sync collections';

  Future<void> deleteFromDrive(WidgetTester tester) async {
    await open(tester, 'Space in Drive');
    await tap(tester, find.text('Delete from Drive…'));
  }

  testWidgets('pausing holds background downloads until turned off', (tester) async {
    await openSettings(tester, ['Data and battery']);
    await tap(tester, find.text('Pause'));
    await tap(tester, find.text('Until I turn it back on'));
    expect((await engine.settings().first).pause, isA<PausedIndefinitely>());

    await tap(tester, find.text('Pause'));
    await tap(tester, find.text('Off'));
    expect((await engine.settings().first).pause, isA<Running>());
  });

  testWidgets('the bug button shares the engine\'s diagnostics alone, once the user says so', (tester) async {
    await openSettings(tester, []);
    await tap(tester, find.byTooltip('Send diagnostics'));
    expect(engine.sharedDiagnostics, isEmpty);

    await tap(tester, inDialog('Send'));
    expect(engine.sharedDiagnostics, ['']);
  });

  testWidgets('the picked daily limit is kept', (tester) async {
    await openSettings(tester, ['Data and battery']);
    await tap(tester, find.text('Data limit'));
    await tap(tester, find.textContaining('5'));
    expect((await engine.settings().first).dailyLimit, DailyLimit.fiveGb);
  });

  testWidgets('a mobile data switch lets its kind of work use mobile data', (tester) async {
    await openSettings(tester, ['Data and battery']);
    await tap(tester, find.widgetWithText(SwitchListTile, 'Previews').first);
    expect((await engine.settings().first).onMobile, contains(DataKind.previews));
  });

  testWidgets('Download previews now asks about mobile data only when the engine needs it', (tester) async {
    await openSettings(tester, ['Storage']);
    engine.mobileConsent[NowAction.downloadPreviews] = {DataKind.previews};
    await open(tester, 'Download 312 previews now');
    await tap(tester, find.text('Use mobile data'));
    expect(engine.previewsNowOnMobileData.last, isTrue);

    engine.mobileConsent.clear();
    await open(tester, 'Download 312 previews now');
    expect(find.text('Use mobile data?'), findsNothing);
    expect(engine.previewsNowOnMobileData.last, isFalse);
  });

  testWidgets('Sync now asks about mobile data only when the engine needs it', (tester) async {
    await openSettings(tester, backupPages, sync: const SyncStatus(on: true));
    engine.mobileConsent[NowAction.sync] = {DataKind.backup};
    await tap(tester, find.text('Sync now'));
    // Pumped past the dialog's animation, not settled, from here: the running sync's bar has no end.
    await tester.tap(find.text('Use mobile data'));
    await tester.pump(const Duration(seconds: 1));
    expect(engine.syncNowOnMobileData.last, isTrue);

    await engine.cancelSync();
    engine.mobileConsent.clear();
    await tester.pump();
    await tester.tap(find.text('Sync now'));
    await tester.pump(const Duration(seconds: 1));
    expect(find.text('Use mobile data?'), findsNothing);
    expect(engine.syncNowOnMobileData.last, isFalse);
  });

  testWidgets('a backup that fails leaves the user on Backup', (tester) async {
    await openSettings(tester, backupPages);
    engine
      ..keptPassphrase = '1'
      ..backupEnd = const BackupFailed(Cause.noSpace);
    await tap(tester, find.text('Export backup to a file'));
    await tap(tester, find.text('Collections'));
    await tap(tester, find.text('Close'));
    expect(find.byType(BackupPage), findsOneWidget, reason: 'back on the page, not popped past it');
  });

  testWidgets('Cancel ends a backup being written, back on Backup with nothing said', (tester) async {
    await openSettings(tester, backupPages);
    engine
      ..keptPassphrase = '1'
      ..holdBackup = Completer<void>();
    await tap(tester, find.text('Export backup to a file'));
    await tester.tap(find.text('Collections'));
    for (var i = 0; i < 10; i++) {
      await tester.pump(const Duration(milliseconds: 100));
    }
    expect(find.text('Exporting…'), findsOneWidget);

    await tap(tester, find.text('Cancel'));
    expect(find.byType(AlertDialog), findsNothing);
    expect(find.byType(BackupPage), findsOneWidget);
  });

  testWidgets('an encrypted backup asks for its passphrase, kept only on Got it', (tester) async {
    await openSettings(tester, backupPages);
    await tap(tester, find.text('Export backup to a file'));
    await tap(tester, find.text('Collections'));
    await tap(tester, find.text('Cancel'));
    expect(engine.keptPassphrase, isNull);

    await tap(tester, find.text('Export backup to a file'));
    await tap(tester, find.text('Collections'));
    await tap(tester, find.text('Got it'));
    expect(engine.keptPassphrase, isNotNull);
    expect(engine.encrypted, isTrue, reason: 'then on to the backup itself');
  });

  testWidgets('an unencrypted backup needs no passphrase', (tester) async {
    await openSettings(tester, backupPages);
    await tap(tester, find.text('Export backup to a file'));
    await tap(tester, find.text('Encrypt with your recovery key'));
    await tap(tester, find.text('Collections'));
    expect(engine.keptPassphrase, isNull);
    expect(engine.encrypted, isFalse);
  });

  testWidgets('a restore merges only once the user agrees', (tester) async {
    await openSettings(tester, backupPages);
    await open(tester, 'Restore backup from a file');
    expect(find.byType(AlertDialog), findsOneWidget);
    expect(engine.restored, isFalse, reason: 'nothing changes before the user agrees');

    await tap(tester, find.descendant(of: find.byType(AlertDialog), matching: find.text('Restore')));
    expect(engine.restored, isTrue);
  });

  testWidgets('a file refused on inspection is explained and changes nothing', (tester) async {
    await openSettings(tester, backupPages);
    engine.restoreFile = const RefusedFile(BackupRefusal.madeByNewer);
    await open(tester, 'Restore backup from a file');
    expect(find.byType(AlertDialog), findsOneWidget);
    expect(engine.restored, isFalse);
  });

  testWidgets('a backup refused while restoring is explained and changes nothing', (tester) async {
    await openSettings(tester, backupPages);
    engine.restoreRefusal = BackupRefusal.incomplete;
    await open(tester, 'Restore backup from a file');
    await tap(tester, find.descendant(of: find.byType(AlertDialog), matching: find.text('Restore')));
    expect(find.byType(AlertDialog), findsOneWidget);
    expect(engine.restored, isFalse);
  });

  testWidgets('a failed credential stops a restore before any file is read', (tester) async {
    await openSettings(tester, backupPages);
    engine.auth = AuthOutcome.failed;
    await open(tester, 'Restore backup from a file');
    expect(find.byType(AlertDialog), findsNothing);
  });

  testWidgets('the first switch-on with no passphrase makes and shows a new one, then is on', (tester) async {
    await openSettings(tester, backupPages);
    await tap(tester, find.text(sameChoices));
    await tap(tester, find.text('Turn on'));
    await keepAlsoBackUp(tester);
    await tap(tester, find.text('Got it'));
    expect(engine.choiceSync.on, isTrue);
  });

  // The phone keeps a key's text only within two minutes of an unlock; the turn-on
  // credential came before minutes on the key dialog.
  testWidgets('a recovery key kept long after the credential asks again, so this phone can show it', (tester) async {
    await openSettings(tester, backupPages);
    await tap(tester, find.text(sameChoices));
    await tap(tester, find.text('Turn on'));
    await keepAlsoBackUp(tester);
    await tester.pump(const Duration(minutes: 3));
    await tap(tester, find.text('Got it'));

    expect(await engine.passphraseKnown(), isTrue);
    expect(engine.choiceSync.on, isTrue);
  });

  testWidgets('data on Drive this app can\'t join leaves sync off and says why', (tester) async {
    await openSettings(tester, backupPages);
    engine
      ..keptPassphrase = '1'
      ..driveDataRefusal = TurnOnRefusal.newerApp;
    await tap(tester, find.text(sameChoices));
    await tap(tester, find.text('Turn on'));
    await keepAlsoBackUp(tester);

    expect(find.byType(AlertDialog), findsOneWidget);
    expect(engine.choiceSync.on, isFalse);
  });

  testWidgets('the level picked when turning sync on is the one kept', (tester) async {
    await openSettings(tester, backupPages);
    await tap(tester, find.text(sameChoices));
    await tap(tester, find.text('Turn on'));
    await tap(tester, inDialog('Photo details'));
    await tap(tester, find.text('Got it'));

    expect(engine.choiceSync.on, isTrue);
    expect((await engine.settings().first).syncBackup, BackupLevel.details);
  });

  testWidgets('the level picked is kept when the page closes while sync turns on', (tester) async {
    await openSettings(tester, backupPages);
    // Joining a library this phone has the passphrase of: nothing more to ask.
    engine
      ..libraryPassphrase = 'K7M29QXAH4TB0WZ1R8CDNP3E'
      ..keptPassphrase = 'K7M29QXAH4TB0WZ1R8CDNP3E';
    final joining = engine.holdTurnOn = Completer();
    await tap(tester, find.text(sameChoices));
    await tap(tester, find.text('Turn on'));
    await tap(tester, inDialog('Photo details'));
    await tester.pageBack();
    await tester.pumpAndSettle();
    joining.complete();
    await tester.pumpAndSettle();

    expect((await engine.settings().first).syncBackup, BackupLevel.details);
  });

  testWidgets('during a timed pause the Pause dialog still offers its options as radios', (tester) async {
    await openSettings(tester, ['Data and battery']);
    await engine.updateSettings(SetPause(PausedUntil(DateTime.now().add(const Duration(hours: 1)))));
    await tester.pumpAndSettle();
    await tap(tester, find.text('Pause'));

    expect(
      find.byWidgetPredicate((w) => w is Semantics && w.properties.inMutuallyExclusiveGroup == true),
      findsWidgets,
    );
  });

  testWidgets('the level picked when turning sync on isn\'t kept if sync doesn\'t turn on', (tester) async {
    await openSettings(tester, backupPages);
    engine.driveDataRefusal = TurnOnRefusal.newerApp;
    await tap(tester, find.text(sameChoices));
    await tap(tester, find.text('Turn on'));
    await tap(tester, inDialog('Photo details'));

    expect((await engine.settings().first).syncBackup, BackupLevel.data);
  });

  testWidgets('joining asks for the library\'s passphrase, again after a wrong one', (tester) async {
    await openSettings(tester, backupPages);
    engine.libraryPassphrase = 'K7M29QXAH4TB0WZ1R8CDNP3E';
    await tap(tester, find.text(sameChoices));
    await tap(tester, find.text('Turn on'));
    await keepAlsoBackUp(tester);
    await tester.enterText(find.byType(TextField), 'ZZZZ9QXAH4TB0WZ1R8CDNP3E');
    await tap(tester, find.text('Continue'));
    expect(engine.choiceSync.on, isFalse);

    await tester.enterText(find.byType(TextField), 'K7M29QXAH4TB0WZ1R8CDNP3E');
    await tap(tester, find.text('Continue'));
    expect(engine.choiceSync.on, isTrue);
  });

  testWidgets('joining accepts a recovery key typed in lower case with dashes', (tester) async {
    await openSettings(tester, backupPages);
    engine.libraryPassphrase = 'K7M29QXAH4TB0WZ1R8CDNP3E';
    await tap(tester, find.text(sameChoices));
    await tap(tester, find.text('Turn on'));
    await keepAlsoBackUp(tester);
    await tester.enterText(find.byType(TextField), 'k7m2-9qxa-h4tb-0wz1-r8cd-np3e');
    await tap(tester, find.text('Continue'));
    expect(engine.choiceSync.on, isTrue);
  });

  testWidgets('turning sync off asks first', (tester) async {
    await openSettings(tester, backupPages, sync: const SyncStatus(on: true));
    await tap(tester, find.text(sameChoices));
    expect(engine.choiceSync.on, isTrue, reason: 'nothing changes before the user agrees');

    await tap(tester, find.text('Turn off'));
    expect(engine.choiceSync.on, isFalse);
  });

  testWidgets('Show passphrase asks for the credential first', (tester) async {
    // Set before Backup opens, which reads whether one is kept.
    await openSettings(tester, []);
    engine
      ..keptPassphrase = 'K7M29QXAH4TB0WZ1R8CDNP3E'
      ..auth = AuthOutcome.failed;
    await open(tester, 'Backup and sync');
    await open(tester, 'Show recovery key');
    expect(find.text('K7M2 9QXA H4TB 0WZ1 R8CD NP3E'), findsNothing);

    engine.auth = AuthOutcome.passed;
    await tap(tester, find.text('Show recovery key'));
    expect(find.text('K7M2 9QXA H4TB 0WZ1 R8CD NP3E'), findsOneWidget);
  });

  testWidgets('tapping a shown passphrase copies it', (tester) async {
    // Set before Backup opens, which reads whether one is kept.
    await openSettings(tester, []);
    engine.keptPassphrase = 'K7M29QXAH4TB0WZ1R8CDNP3E';
    await open(tester, 'Backup and sync');
    await open(tester, 'Show recovery key');
    await tap(tester, find.text('Tap to copy'));
    expect(engine.copied, 'K7M29QXAH4TB0WZ1R8CDNP3E');
  });

  testWidgets('deleting Light View\'s data in Drive asks first, turns sync off and shows it going on', (tester) async {
    await openSettings(tester, backupPages, sync: const SyncStatus(on: true));
    await deleteFromDrive(tester);
    expect(engine.driveDataDeleted, isFalse, reason: 'nothing changes before the user agrees');

    await tap(tester, inDialog('Delete'));
    expect(engine.driveDataDeleted, isTrue);
    expect(engine.choiceSync.on, isFalse);
    expect(find.text('Deleting Light View data in Drive'), findsOneWidget);
    expect(find.text('Space in Drive'), findsNothing);

    await tester.pumpAndSettle(engine.deleteTakes);
    expect(find.text('Deleting Light View data in Drive'), findsNothing);
    expect(find.text('Space in Drive'), findsOneWidget);
  });

  testWidgets('a deletion under way can be cancelled, and sync stays off', (tester) async {
    await openSettings(tester, backupPages, sync: const SyncStatus(on: true));
    await deleteFromDrive(tester);
    await tap(tester, inDialog('Delete'));

    await tap(tester, find.text('Cancel'));
    await tap(tester, find.text('Stop deleting'));

    expect(find.text('Deleting Light View data in Drive'), findsNothing);
    expect(engine.choiceSync.on, isFalse);
  });

  testWidgets('Delete from Drive hides only once Drive is known to hold none', (tester) async {
    await openSettings(tester, backupPages);
    engine.driveReachable = false;
    await tap(tester, find.byTooltip('Back'));
    await open(tester, 'Backup and sync');
    await open(tester, 'Space in Drive');
    expect(find.text('Delete from Drive…'), findsOneWidget, reason: 'without access to Drive it can\'t be known');

    await tap(tester, inDialog('OK'));
    engine
      ..driveAccess = true
      ..driveReachable = true;
    await tap(tester, find.byTooltip('Back'));
    await open(tester, 'Backup and sync');
    await open(tester, 'Space in Drive');
    expect(find.text('Delete from Drive…'), findsNothing);
  });

  testWidgets('Space in Drive shows what Light View takes there, and its parts when tapped', (tester) async {
    await openSettings(tester, backupPages);
    final space = engine.driveSpaceGives;
    final row = find.widgetWithText(ListTile, 'Space in Drive');
    await tester.scrollUntilVisible(row, 300, scrollable: find.byType(Scrollable).last);
    expect(find.descendant(of: row, matching: find.textContaining(formatBytes(l10n, space.total))), findsOneWidget);

    await tap(tester, row);
    expect(
      find.descendant(of: find.byType(AlertDialog), matching: find.text(formatBytes(l10n, space.choices))),
      findsOneWidget,
    );
  });

  testWidgets('the Backup row keeps the level picked in its dialog', (tester) async {
    await openSettings(tester, backupPages, sync: const SyncStatus(on: true));
    await tap(tester, find.text('Backup'));
    await tap(tester, inDialog('Photo details'));

    expect((await engine.settings().first).syncBackup, BackupLevel.details);
  });

  testWidgets('while a sync runs, Cancel stops it', (tester) async {
    await openSettings(tester, backupPages, sync: const SyncStatus(on: true));
    engine.setStatus(
      const LibraryStatus(state: SyncState.upToDate, running: Stage.fetchDetails, active: {Stage.fetchDetails}),
    );
    // Pumped, not settled: the running sync's bar has no end.
    await tester.pump();
    await tester.pump();
    await tester.tap(find.text('Cancel'));

    expect(engine.syncCancelled, isTrue);
  });

  testWidgets('Devices asks for the recovery key while sync is off here, and leads to Backup', (tester) async {
    await openSettings(tester, []);
    await openDevices(tester);
    expect(find.byType(StateView), findsOneWidget);
    await tap(tester, find.text('Open Backup and sync'));
    expect(find.byType(BackupPage), findsOneWidget);
  });

  testWidgets('removing a device asks for the credential, then shows the new recovery key this phone keeps', (
    tester,
  ) async {
    await openSettings(tester, [], sync: const SyncStatus(on: true));
    await openDevices(tester);
    engine.auth = AuthOutcome.failed;
    await tap(tester, find.text('Remove'));
    await tap(tester, find.descendant(of: find.byType(AlertDialog), matching: find.text('Remove')));
    expect(engine.removedDevices, isEmpty, reason: 'nothing changes without the credential');

    engine.auth = AuthOutcome.passed;
    await tap(tester, find.text('Remove'));
    await tap(tester, find.descendant(of: find.byType(AlertDialog), matching: find.text('Remove')));
    expect(find.text('R3M0 VEDK EYQX AH4T B0WZ 1R8C'), findsOneWidget);
    expect(await engine.passphraseKnown(), isTrue);
  });

  testWidgets('a wide window keeps the list and opens the picked page beside it', (tester) async {
    tester.view
      ..devicePixelRatio = 1
      ..physicalSize = const Size(1000, 600);
    addTearDown(tester.view.reset);
    await openSettings(tester, ['Data and battery']);
    expect(find.text('Data limit'), findsOneWidget);
    expect(find.text('Smart features'), findsOneWidget);
    expect(find.byType(BackButton), findsOneWidget);

    await tap(tester, find.text('Storage'));
    expect(find.text('Data limit'), findsNothing);
    await tap(tester, find.byType(BackButton));
    expect(find.text('Smart features'), findsNothing);
  });

  testWidgets('a second notification tap to the same page opens it again', (tester) async {
    await openSettings(tester, []);
    engine.tapNotification(Destination.backup);
    await tester.pumpAndSettle();
    await tap(tester, find.byTooltip('Back'));
    expect(find.byType(BackupPage), findsNothing);

    engine.tapNotification(Destination.backup);
    await tester.pumpAndSettle();
    expect(find.byType(BackupPage), findsOneWidget);
  });
}
