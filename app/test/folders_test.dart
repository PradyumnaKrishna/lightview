// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:intl/intl.dart';
import 'package:light_view/domain/models/drive_folders.dart';
import 'package:light_view/domain/models/outcome.dart';
import 'package:light_view/domain/models/scope.dart';
import 'package:light_view/domain/models/sync.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/presentation/folders/add_folder_page.dart';
import 'package:light_view/presentation/folders/phone_folder_tile.dart';
import 'package:light_view/ui/components/media_tile.dart';

import 'pump_app.dart';

void main() {
  late FakeEngine engine;

  Future<void> start(WidgetTester tester, FakeEngine fake) async {
    engine = fake;
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
  }

  Future<void> tap(WidgetTester tester, Finder finder) async {
    await tester.ensureVisible(finder);
    await tester.pumpAndSettle();
    await tester.tap(finder);
    await tester.pumpAndSettle();
  }

  testWidgets('a first run goes from Google Drive to adding a folder', (tester) async {
    await start(tester, FakeEngine(itemCount: 0, signedIn: false));
    // With no library in Drive, signing in goes straight on to Add a folder.
    await tap(tester, find.text('Google Drive'));
    await tap(tester, find.text('Library'));
    await tap(tester, find.text('Add this folder'));

    expect((await engine.libraryFolders()).map((f) => f.name), ['Library']);
  });

  testWidgets('with no Google client yet, signing in opens its setup first', (tester) async {
    await start(tester, FakeEngine(itemCount: 0, signedIn: false)..googleClientId = null);
    await tap(tester, find.text('Google Drive'));
    await tap(tester, find.text('Import client file'));

    expect(await engine.googleClient(), isNotNull);
    expect(find.text('Your client'), findsOneWidget);
  });

  testWidgets('the phone\'s photos join the library from the first question, without an account', (tester) async {
    await start(tester, FakeEngine(itemCount: 0, signedIn: false)..askGives = PhoneAccess.partial);
    await tap(tester, find.text('On this phone'));
    await tap(tester, find.text('Continue'));

    expect((await engine.libraryFolders()).map((f) => f.onPhone), [true]);
    expect(find.text('Pick more'), findsOneWidget);
  });

  testWidgets('a photo of the phone\'s goes to the Trash, not the Archive, and comes back with Restore', (
    tester,
  ) async {
    final fake = FakeEngine(itemCount: 30)..putOnPhone(30);
    await fake.addPhone();
    await start(tester, fake);
    await tester.longPress(find.byType(MediaTile).first);
    await tester.pumpAndSettle();
    expect(find.text('Archive'), findsNothing);
    await tap(tester, find.text('Trash'));

    expect(engine.inTrash, hasLength(1));
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Trash'));
    await tap(tester, find.byType(MediaTile).first);
    await tap(tester, find.text('Restore'));

    expect(engine.inTrash, isEmpty);
  });

  testWidgets('a library found in Drive after signing in asks for its recovery key, then syncs', (tester) async {
    await start(tester, FakeEngine(itemCount: 0, signedIn: false)..libraryPassphrase = 'K7M29QXAH4TB0WZ1R8CDNP3E');
    await tap(tester, find.text('Google Drive'));
    await tap(tester, find.text('Continue'));
    await tester.enterText(find.byType(TextField), 'K7M29QXAH4TB0WZ1R8CDNP3E');
    await tap(tester, find.descendant(of: find.byType(AlertDialog), matching: find.text('Continue')));

    expect(engine.choiceSync.on, isTrue);
  });

  testWidgets('joining a library with folders lands on them, to pick which this phone shows', (tester) async {
    final fake = FakeEngine(itemCount: 0, signedIn: false)
      ..libraryPassphrase = 'K7M29QXAH4TB0WZ1R8CDNP3E'
      ..notShown.add((key: 'drive:tablet', name: 'Tablet photos', encryption: Encryption.plain));
    await start(tester, fake);
    await tap(tester, find.text('Google Drive'));
    await tap(tester, find.text('Continue'));
    await tester.enterText(find.byType(TextField), 'K7M29QXAH4TB0WZ1R8CDNP3E');
    await tap(tester, find.descendant(of: find.byType(AlertDialog), matching: find.text('Continue')));
    // The Backup question: any choice closes it.
    await tap(tester, find.descendant(of: find.byType(AlertDialog), matching: find.byType(ListTile)).first);
    await tap(tester, find.text('Show on this phone'));

    expect((await engine.libraryFolders()).map((f) => f.name), ['Tablet photos']);
  });

  testWidgets('a crypt remote asks for rclone.conf once, then browses its folder', (tester) async {
    await start(tester, FakeEngine(itemCount: 0));
    await tap(tester, find.text('Google Drive'));
    await tap(tester, find.text('Encrypted (rclone)'));
    await tap(tester, find.text('Import rclone.conf').last);
    expect(find.text('2024'), findsOneWidget);

    // Kept: switching away and back browses at once.
    await tap(tester, find.text('A Drive folder'));
    await tap(tester, find.text('Encrypted (rclone)'));
    expect(engine.cryptImports, 1);
    expect(find.text('2024'), findsOneWidget);
  });

  testWidgets('a config that doesn\'t open the library is explained and not kept', (tester) async {
    await start(
      tester,
      FakeEngine(itemCount: 0)..importGives = const CryptUnusable(CryptProblem.doesNotOpenFolder, subject: 'Library'),
    );
    await tap(tester, find.text('Google Drive'));
    await tap(tester, find.text('Encrypted (rclone)'));
    await tap(tester, find.text('Import rclone.conf').last);

    expect(find.byType(AlertDialog), findsOneWidget);
    expect(await engine.cryptRemote(), isNull);
  });

  testWidgets('signed out, the library stays on the phone under a banner', (tester) async {
    await start(tester, FakeEngine(itemCount: 2000, signedIn: false));
    expect(find.byType(MaterialBanner), findsOneWidget);
    expect(find.byType(MediaTile), findsWidgets);
  });

  testWidgets('two banners take the status bar\'s inset once', (tester) async {
    tester.view.padding = const FakeViewPadding(top: 120);
    addTearDown(tester.view.reset);
    final fake = FakeEngine(itemCount: 2000, signedIn: false);
    await fake.addPhone();
    await start(tester, fake);

    final banners = find.byType(MaterialBanner);
    expect(banners, findsNWidgets(2));
    expect(tester.getTopLeft(banners.last).dy, tester.getBottomLeft(banners.first).dy);
  });

  Future<void> openFolder(WidgetTester tester) async {
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Folders'));
    await tap(tester, find.text('Library').last);
  }

  /// A screen tall enough that a folder's whole grid is built.
  void tallScreen(WidgetTester tester) {
    tester.view
      ..physicalSize = const Size(800, 8000)
      ..devicePixelRatio = 1;
    addTearDown(tester.view.reset);
  }

  testWidgets('with sync on, removing a folder from this phone asks first, and keeps it in the library', (
    tester,
  ) async {
    await start(tester, FakeEngine(itemCount: 2000)..choiceSync = const SyncStatus(on: true));
    await openFolder(tester);
    await tap(tester, find.text('Remove from this phone'));
    expect(await engine.libraryFolders(), isNotEmpty, reason: 'nothing changes before the user agrees');

    await tap(tester, find.widgetWithText(FilledButton, 'Remove'));
    expect(await engine.libraryFolders(), isEmpty);
    expect(await engine.notShownFolders(), isNotEmpty, reason: 'still in the library');
  });

  testWidgets('with sync off, removing a folder takes it out of the library, nowhere to show again', (tester) async {
    await start(tester, FakeEngine(itemCount: 2000));
    await openFolder(tester);
    await tap(tester, find.text('Remove folder'));
    await tap(tester, find.widgetWithText(FilledButton, 'Remove'));

    expect(await engine.libraryFolders(), isEmpty);
    expect(await engine.notShownFolders(), isEmpty);
  });

  testWidgets('an encrypted library folder needs this phone\'s crypt config to show', (tester) async {
    final fake = FakeEngine(itemCount: 0)
      ..notShown.add((key: 'drive:vault', name: 'Vault', encryption: Encryption.crypt))
      ..cryptFits = false;
    await start(tester, fake);
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Folders'));
    await tap(tester, find.text('Show on this phone'));

    expect(await engine.libraryFolders(), isEmpty);
  });

  testWidgets('a renamed folder shows its new name', (tester) async {
    await start(tester, FakeEngine(itemCount: 2000));
    await openFolder(tester);
    await tap(tester, find.byTooltip('Rename'));
    await tester.enterText(find.byType(TextField), 'Pictures');
    await tap(tester, find.widgetWithText(FilledButton, 'Rename'));

    expect(find.text('Pictures'), findsOneWidget);
    await tap(tester, find.byTooltip('Back'));
    expect(find.text('Pictures'), findsOneWidget, reason: 'Cloud folders shows it too');
  });

  Finder tick(String name) => find.descendant(of: find.widgetWithText(ListTile, name), matching: find.byType(Checkbox));

  testWidgets('unticking a folder hides it on this phone, ticking shows it again', (tester) async {
    await start(tester, FakeEngine(itemCount: 2000));
    await openFolder(tester);
    await tap(tester, tick('2026'));
    await tap(tester, find.text('On this phone'));
    expect(engine.hiddenSubfolders[1], {'2026'});

    await tap(tester, tick('2026'));
    expect(engine.hiddenSubfolders[1], isEmpty);
  });

  testWidgets('choosing the phone\'s folders, unticking one hides it and ticking shows it again', (tester) async {
    final fake = FakeEngine(itemCount: 2000);
    // The phone takes the library's place, so its folders are the fake's.
    await fake.removeFolder(1, fromLibrary: true);
    await fake.addPhone();
    await start(tester, fake);
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Folders'));
    await tap(tester, find.text('On this phone').last);
    await tap(tester, find.byTooltip('Choose folders'));

    await tap(tester, find.text('2026'));
    expect(engine.hiddenSubfolders[1], {'2026'});
    await tap(tester, find.text('2026'));
    expect(engine.hiddenSubfolders[1], isEmpty);
  });

  testWidgets('a folder gone from Drive since it was listed stays as it was', (tester) async {
    await start(tester, FakeEngine(itemCount: 2000));
    await openFolder(tester);
    engine.goneSubfolders.add('2026');
    await tap(tester, tick('2026'));
    await tap(tester, find.text('On this phone'));

    expect(engine.hiddenSubfolders[1] ?? {}, isEmpty);
    expect(tester.widget<Checkbox>(tick('2026')).value, isTrue, reason: 'the tick goes back');
  });

  testWidgets('a folder can be hidden on all devices, and ticking shows it everywhere again', (tester) async {
    await start(tester, FakeEngine(itemCount: 2000));
    await openFolder(tester);
    await tap(tester, tick('2026'));
    await tap(tester, find.text('On all devices'));
    expect(engine.hiddenEverywhere[1], {'2026'});

    await tap(tester, tick('2026'));
    expect(engine.hiddenEverywhere[1], isEmpty);
  });

  Future<int> own(String path) async => (await engine.days(FolderScope(1, path))).fold<int>(0, (n, d) => n + d.count);

  testWidgets('a folder lists its folders with ticks above its own photos', (tester) async {
    await start(tester, FakeEngine(itemCount: 2000));
    final year = (await engine.subfolders(1, '')).firstWhere((s) => s.folders > 0 && s.photos + s.videos > 0);
    await openFolder(tester);
    await tap(tester, find.text(year.name));

    final month = (await engine.subfolders(1, year.path)).first.name;
    expect(tester.getTopLeft(tick(month)).dy, lessThan(tester.getTopLeft(find.byType(MediaTile).first).dy));
  });

  testWidgets('a folder opened from its parent shows the photos directly in it', (tester) async {
    tallScreen(tester);
    await start(tester, FakeEngine(itemCount: 2000));
    await openFolder(tester);
    await tap(tester, find.text('2026'));
    final month = (await engine.subfolders(1, '2026')).first;
    await tap(tester, find.text(month.name));

    expect(find.byType(MediaTile), findsNWidgets(await own(month.path)));
  });

  testWidgets('a folder opens its own folders, and fills in part above a hidden one', (tester) async {
    await start(tester, FakeEngine(itemCount: 2000));
    await openFolder(tester);
    await tap(tester, find.text('2026'));
    final month = (await engine.subfolders(1, '2026')).first.name;
    await tap(tester, tick(month));
    await tap(tester, find.text('On this phone'));
    expect(engine.hiddenSubfolders[1], {'2026/$month'});

    await tap(tester, find.byTooltip('Back'));
    expect(tester.widget<Checkbox>(tick('2026')).value, isNull, reason: 'shown, with a folder inside hidden');
  });

  Future<void> openCloudFolders(WidgetTester tester, FakeEngine fake) async {
    await start(tester, fake);
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Folders'));
  }

  testWidgets('an idle folder row shows what the folder holds', (tester) async {
    await openCloudFolders(tester, FakeEngine(itemCount: 2000));
    final f = (await engine.libraryFolders()).single;

    expect(find.textContaining(NumberFormat('#,##0', 'en').format(f.photos)), findsOneWidget);
  });

  testWidgets('a folder row shows how far reading its details has come', (tester) async {
    final fake = FakeEngine(itemCount: 2000);
    fake.setFolderScan(1, ScanComplete(DateTime.now(), added: 0, changed: 0, missing: 0), awaitingDetails: 500);
    await openCloudFolders(tester, fake);

    expect(find.textContaining('1,500'), findsOneWidget);
  });

  testWidgets('a folder Drive no longer opens leads to reconnecting it', (tester) async {
    final fake = FakeEngine(itemCount: 2000);
    fake.setFolderScan(1, const ScanListing(120, waitingFor: Cause.noPermission));
    await openCloudFolders(tester, fake);
    await tap(tester, find.text('Library').last);
    await tap(tester, find.text('Reconnect'));

    expect(find.byWidgetPredicate((w) => w is AddFolderPage && w.reconnect?.id == 1), findsOneWidget);
  });

  testWidgets('gone files selected and deleted leave the list; the others stay', (tester) async {
    await start(tester, FakeEngine(itemCount: 2000));
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Folders'));
    // Gone files are listed from their folder's page, not its row.
    await tap(tester, find.text('Library').last);
    await tap(tester, find.text('3 gone from Drive'));
    await tester.longPress(find.text('IMG_0412.jpg'));
    await tester.pumpAndSettle();
    await tap(tester, find.byTooltip('Delete from this phone'));
    await tap(tester, find.text('Delete'));

    expect(find.text('IMG_0412.jpg'), findsNothing);
    expect(find.text('IMG_0413.jpg'), findsOneWidget);
  });

  testWidgets('hiding a phone folder flips optimistically and rolls back with a toast on failure', (tester) async {
    final pending = Completer<ShowSubfolderResult>();
    final fake = _SlowPhoneFolders(itemCount: 2000, onShow: () => pending.future);
    await fake.removeFolder(1, fromLibrary: true);
    await fake.addPhone();
    await start(tester, fake);
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Folders'));
    await tap(tester, find.text('On this phone').last);
    await tap(tester, find.byTooltip('Choose folders'));

    final tile = find.byType(PhoneFolderTile).first;
    expect(
      tester.widget<SelectionTick>(find.descendant(of: tile, matching: find.byType(SelectionTick))).selected,
      isTrue,
    );

    await tester.tap(tile);
    await tester.pump();

    // Flipped immediately while the engine call is still in flight.
    expect(
      tester.widget<SelectionTick>(find.descendant(of: tile, matching: find.byType(SelectionTick))).selected,
      isFalse,
    );
    expect(find.descendant(of: tile, matching: find.text('Hidden on this phone')), findsOneWidget);

    pending.completeError(PlatformException(code: 'io'));
    await tester.pumpAndSettle();

    expect(
      tester.widget<SelectionTick>(find.descendant(of: tile, matching: find.byType(SelectionTick))).selected,
      isTrue,
    );
    expect(find.text("Couldn't hide this folder"), findsOneWidget);
  });

  testWidgets('hiding a phone folder from its own page flips optimistically and rolls back on failure', (tester) async {
    final pending = Completer<ShowSubfolderResult>();
    final fake = _SlowPhoneFolders(itemCount: 2000, onShow: () => pending.future);
    await fake.removeFolder(1, fromLibrary: true);
    await fake.addPhone();
    await start(tester, fake);
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Folders'));
    await tap(tester, find.text('On this phone').last);
    await tap(tester, find.byType(PhoneFolderTile).first);

    expect(find.byTooltip('Hide this folder'), findsOneWidget);

    await tester.tap(find.byTooltip('Hide this folder'));
    await tester.pump();

    // Flipped immediately while the engine call is still in flight.
    expect(find.byTooltip('Show on this phone'), findsOneWidget);
    expect(find.text('Hidden on this phone'), findsOneWidget);

    pending.completeError(PlatformException(code: 'io'));
    await tester.pumpAndSettle();

    expect(find.byTooltip('Hide this folder'), findsOneWidget);
    expect(find.text("Couldn't hide this folder"), findsOneWidget);
  });
}

class _SlowPhoneFolders extends FakeEngine {
  _SlowPhoneFolders({required super.itemCount, required this.onShow});

  final Future<ShowSubfolderResult> Function() onShow;

  @override
  Future<ShowSubfolderResult> showSubfolder(
    int folderId,
    String path, {
    required bool shown,
    bool everywhere = false,
  }) => onShow();
}
