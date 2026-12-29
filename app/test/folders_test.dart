// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:go_router/go_router.dart';
import 'package:light_view/domain/models/drive_folders.dart';
import 'package:light_view/domain/models/library_status.dart';
import 'package:light_view/domain/models/opened.dart';
import 'package:light_view/domain/models/outcome.dart';
import 'package:light_view/domain/models/scope.dart';
import 'package:light_view/domain/models/sync.dart';
import 'package:light_view/domain/models/trash_move.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/presentation/folders/account_avatar.dart';
import 'package:light_view/presentation/folders/add_folder_page.dart';
import 'package:light_view/presentation/folders/folder_tile.dart';
import 'package:light_view/routing/routes.dart';
import 'package:light_view/ui/components/action_pill.dart';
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

  testWidgets('with no Google client yet, setting one up comes first and signing in goes on', (tester) async {
    await start(tester, FakeEngine(itemCount: 0, signedIn: false)..googleClientId = null);
    await tap(tester, find.text('Google Drive'));
    await tap(tester, find.text('Import file'));

    expect(find.text('Your client is set up'), findsNothing, reason: 'signing in goes on by itself');
    await tap(tester, find.text('Library'));
    await tap(tester, find.text('Add this folder'));
    expect((await engine.libraryFolders()).map((f) => f.account), [FakeEngine.userEmail]);
  });

  testWidgets('changing the Google client signs every account out, but only once a way is chosen', (tester) async {
    await start(tester, FakeEngine(itemCount: 30));
    unawaited(GoRouter.of(tester.element(find.byType(Scaffold).first)).push(Routes.settingsGoogleClient));
    await tester.pumpAndSettle();
    await tap(tester, find.text('Change Google client'));
    expect((await engine.accounts()).any((a) => a.signedIn), isTrue);

    await tap(tester, find.text('Import file'));
    expect((await engine.accounts()).any((a) => a.signedIn), isFalse);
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
    final before = await _shown(fake);
    await start(tester, fake);
    await tester.longPress(find.byType(MediaTile).first);
    await tester.pumpAndSettle();
    expect(find.text('Archive'), findsNothing);
    await tap(tester, find.text('Trash'));

    expect(engine.inTrash, hasLength(1));
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Trash'));
    expect(find.text('30 days'), findsOneWidget);
    await tester.longPress(find.byType(MediaTile).first);
    await tester.pumpAndSettle();
    await tap(tester, find.text('Restore'));

    expect(engine.inTrash, isEmpty);
    expect(await _shown(engine), before);
  });

  testWidgets('a photo trashed after it was opened is opened afresh in the Trash, where only the engine can read it', (
    tester,
  ) async {
    final fake = FakeEngine(itemCount: 30)..putOnPhone(30);
    await fake.addPhone();
    final id = (await fake.itemsBetween(timelineScope, DateTime.utc(2000), DateTime.utc(2100))).first.id;
    fake.opened[id] = const OpenedPhoto(path: '/none.jpg', width: 4000, height: 3000);
    await start(tester, fake);
    await tap(tester, find.byType(MediaTile).first);
    await tap(tester, find.text('Trash'));
    fake.opened[id] = const OpenedPhoto(path: null, width: 4000, height: 3000);
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Trash'));
    await tap(tester, find.byType(MediaTile).first);

    expect(fake.trashedPhotosRead, [id]);
  });

  testWidgets('a photo opened in the Trash can only be restored or deleted, and is gone once deleted', (tester) async {
    final fake = FakeEngine(itemCount: 30)..putOnPhone(30);
    await fake.addPhone();
    final before = await _shown(fake);
    final first = (await fake.itemsBetween(timelineScope, DateTime.utc(2000), DateTime.utc(2100))).first.id;
    await fake.moveToTrash({first}, TrashMove.toTrash);
    await start(tester, fake);
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Trash'));
    await tap(tester, find.byType(MediaTile).first);

    expect(find.text('Restore'), findsOneWidget);
    expect(find.text('Share'), findsNothing);
    expect(find.text('Info'), findsNothing);
    await tap(tester, find.text('Delete'));

    expect(find.text('Nothing in the Trash'), findsOneWidget);
    expect(await _shown(engine), before - 1);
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
      ..notShown.add((key: 'drive:tablet', name: 'Tablet photos'));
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

  Future<void> browseDrive(WidgetTester tester, FakeEngine fake) async {
    await start(tester, fake);
    await tap(tester, find.text('Google Drive'));
    await tap(tester, find.text(FakeEngine.userEmail).last);
  }

  testWidgets('an rclone.conf\'s remotes are listed, and a folder added inside one opens with it', (tester) async {
    const scans = (key: 'scans', name: 'scans', wraps: 'gdrive:Scans');
    await browseDrive(tester, FakeEngine(itemCount: 0)..importGives = const CryptImported([FakeEngine.gcrypt, scans]));
    await tap(tester, find.text('Encryption'));
    expect(find.text('Add this folder'), findsNothing);
    await tap(tester, find.text('scans'));
    await tap(tester, find.text('2024'));
    await tap(tester, find.text('Add this folder'));

    expect((await engine.libraryFolders()).single.crypt, scans);
  });

  testWidgets('the path goes back up, to the config\'s remotes too', (tester) async {
    await browseDrive(tester, FakeEngine(itemCount: 0));
    await tap(tester, find.text('Encryption'));
    await tap(tester, find.text('2024'));
    await tap(tester, find.text('gcrypt').first);
    expect(find.text('2023'), findsOneWidget);

    await tap(tester, find.text('rclone.conf'));
    expect(find.text('gdrive:Library'), findsOneWidget);
  });

  testWidgets('a folder in a shared drive is added, and none of the places on the way can be', (tester) async {
    await browseDrive(tester, FakeEngine(itemCount: 0)..driveShares = true);
    final add = find.text('Add this folder');
    expect(find.text('Shared with me'), findsOneWidget);
    expect(add, findsNothing);
    await tap(tester, find.text('Shared drives'));
    expect(add, findsNothing);
    await tap(tester, find.text('Family'));
    await tap(tester, add);

    expect((await engine.libraryFolders()).single.name, 'Family');
  });

  testWidgets('My Drive opened from the start can\'t be added, and the path goes back to the start', (tester) async {
    await browseDrive(tester, FakeEngine(itemCount: 0)..driveShares = true);
    await tap(tester, find.text('My Drive'));
    expect(find.text('Add this folder'), findsNothing);
    await tap(tester, find.text('Drive'));

    expect(find.text('Shared with me'), findsOneWidget);
  });

  testWidgets('a remote of all of My Drive is added whole', (tester) async {
    const whole = (key: 'whole', name: 'whole', wraps: 'gdrive:');
    await browseDrive(tester, FakeEngine(itemCount: 0)..importGives = const CryptImported([whole]));
    await tap(tester, find.text('Encryption'));
    await tap(tester, find.text('Add this folder'));

    expect((await engine.libraryFolders()).single.crypt, whole);
  });

  testWidgets('a folder opened from a pasted link is added itself', (tester) async {
    await browseDrive(tester, FakeEngine(itemCount: 0));
    await tap(tester, find.byTooltip('Paste a folder link'));
    await tester.enterText(find.byType(TextField), 'https://drive.google.com/drive/folders/lib');
    await tap(tester, find.text('Open'));
    await tap(tester, find.text('Add this folder'));

    expect((await engine.libraryFolders()).single.name, 'Library');
  });

  testWidgets('a file without a crypt remote is explained, and Drive stays open', (tester) async {
    await browseDrive(tester, FakeEngine(itemCount: 0)..importGives = const CryptUnusable(CryptProblem.noCryptRemote));
    await tap(tester, find.text('Encryption'));

    expect(find.byType(AlertDialog), findsOneWidget);
    await tap(tester, find.text('OK'));
    expect(find.text('My Drive'), findsOneWidget);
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

  testWidgets('with sync on, removing a folder asks from where, and from this phone keeps it in the library', (
    tester,
  ) async {
    await start(tester, FakeEngine(itemCount: 2000)..choiceSync = const SyncStatus(on: true));
    await openFolder(tester);
    await tap(tester, find.byTooltip('Remove'));
    expect(await engine.libraryFolders(), isNotEmpty, reason: 'nothing changes before the user chooses');

    await tap(tester, find.text('Remove from this phone'));
    expect(await engine.libraryFolders(), isEmpty);
    expect(await engine.notShownFolders(), isNotEmpty, reason: 'still in the library');
  });

  testWidgets('with sync off, removing a folder takes it out of the library, nowhere to show again', (tester) async {
    await start(tester, FakeEngine(itemCount: 2000));
    await openFolder(tester);
    await tap(tester, find.byTooltip('Remove'));
    await tap(tester, find.descendant(of: find.byType(AlertDialog), matching: find.text('Remove')));

    expect(await engine.libraryFolders(), isEmpty);
    expect(await engine.notShownFolders(), isEmpty);
  });

  testWidgets('an encrypted library folder needs this phone\'s crypt config to show', (tester) async {
    final fake = FakeEngine(itemCount: 0)
      ..notShown.add((key: 'drive:vault', name: 'Vault'))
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

  Future<int> own(String path) async => (await engine.days(FolderScope(1, path))).fold<int>(0, (n, d) => n + d.count);

  Finder tile(String name) => find.widgetWithText(FolderTile, name);

  Future<void> select(WidgetTester tester, String name) async {
    await tester.ensureVisible(tile(name));
    await tester.pumpAndSettle();
    await tester.longPress(tile(name));
    await tester.pumpAndSettle();
  }

  testWidgets('selected folders hide on this phone, and show again', (tester) async {
    await start(tester, FakeEngine(itemCount: 2000));
    await openFolder(tester);
    await select(tester, '2026');
    await tap(tester, tile('2025'));
    await tap(tester, find.byTooltip('Hide'));
    await tap(tester, find.text('On this phone'));
    expect(engine.hiddenSubfolders[1], {'2026', '2025'});

    await select(tester, '2026');
    await tap(tester, find.byTooltip('Show'));
    expect(engine.hiddenSubfolders[1], {'2025'});
  });

  testWidgets('a folder can be hidden on all devices, and showing it shows it everywhere', (tester) async {
    await start(tester, FakeEngine(itemCount: 2000));
    await openFolder(tester);
    await select(tester, '2026');
    await tap(tester, find.byTooltip('Hide'));
    await tap(tester, find.text('On all devices'));
    expect(engine.hiddenEverywhere[1], {'2026'});

    await select(tester, '2026');
    await tap(tester, find.byTooltip('Show'));
    expect(engine.hiddenEverywhere[1], isEmpty);
  });

  testWidgets('pinching out shows larger folder tiles, and the size is kept', (tester) async {
    await start(tester, FakeEngine(itemCount: 2000));
    await openFolder(tester);
    final before = tester.getSize(find.byType(FolderTile).first).width;
    final center = tester.getCenter(find.byType(CustomScrollView).last);
    final one = await tester.startGesture(center - const Offset(40, 0));
    final two = await tester.startGesture(center + const Offset(40, 0));
    for (var i = 0; i < 6; i++) {
      await one.moveBy(const Offset(-15, 0));
      await two.moveBy(const Offset(15, 0));
      await tester.pump();
    }
    await one.up();
    await two.up();
    await tester.pumpAndSettle();
    expect(tester.getSize(find.byType(FolderTile).first).width, greaterThan(before));

    final pinched = tester.getSize(find.byType(FolderTile).first).width;
    await tap(tester, find.byTooltip('Back'));
    await tap(tester, find.text('Library').last);
    expect(tester.getSize(find.byType(FolderTile).first).width, pinched);
  });

  testWidgets('back ends a selection before it leaves the folder', (tester) async {
    await start(tester, FakeEngine(itemCount: 2000));
    await openFolder(tester);
    await select(tester, '2026');
    await tester.binding.handlePopRoute();
    await tester.pumpAndSettle();

    expect(tile('2026'), findsOneWidget);
    expect(find.byTooltip('Info'), findsOneWidget, reason: "the folder's own actions are back");
  });

  Future<void> openPhone(WidgetTester tester, FakeEngine fake) async {
    // The phone takes the library's place, so its folders are the fake's.
    await fake.removeFolder(1, fromLibrary: true);
    await fake.addPhone();
    await start(tester, fake);
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Folders'));
    await tap(tester, find.text('Phone photos'));
  }

  testWidgets('the phone\'s folders show actions only once one is selected', (tester) async {
    await openPhone(tester, FakeEngine(itemCount: 2000));
    expect(find.byType(ActionPill), findsNothing);

    await select(tester, '2026');
    await tap(tester, find.byTooltip('Hide'));
    expect(engine.hiddenSubfolders[1], {'2026'});
    expect(find.byType(ActionPill), findsNothing);
  });

  testWidgets('a long press on the phone\'s photos removes them, once agreed', (tester) async {
    final fake = FakeEngine(itemCount: 2000);
    await fake.addPhone();
    await start(tester, fake);
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Folders'));
    await tester.longPress(find.text('Phone photos'));
    await tester.pumpAndSettle();
    expect((await engine.libraryFolders()).any((f) => f.onPhone), isTrue);

    await tap(tester, find.text('Remove'));
    expect((await engine.libraryFolders()).map((f) => f.name), ['Library']);
  });

  testWidgets('a hidden folder still shows what is inside it', (tester) async {
    tallScreen(tester);
    await start(tester, FakeEngine(itemCount: 2000));
    final photos = await own('2026');
    await openFolder(tester);
    await select(tester, '2026');
    await tap(tester, find.byTooltip('Hide'));
    await tap(tester, find.text('On this phone'));
    await tap(tester, tile('2026'));

    expect(find.text('Hidden on this phone'), findsOneWidget);
    expect(find.byType(MediaTile), findsNWidgets(photos));
  });

  testWidgets('a folder gone from Drive since it was listed stays as it was', (tester) async {
    await start(tester, FakeEngine(itemCount: 2000));
    await openFolder(tester);
    engine.goneSubfolders.add('2026');
    await select(tester, '2026');
    await tap(tester, find.byTooltip('Hide'));
    await tap(tester, find.text('On this phone'));

    expect(engine.hiddenSubfolders[1] ?? {}, isEmpty);
    expect(find.text('This folder is no longer in Drive'), findsOneWidget);
  });

  testWidgets('hiding that fails says so and keeps the selection', (tester) async {
    await start(tester, _FailingFolders(itemCount: 2000));
    await openFolder(tester);
    await select(tester, '2026');
    await tap(tester, find.byTooltip('Hide'));
    await tap(tester, find.text('On this phone'));

    expect(find.text("Couldn't hide this folder"), findsOneWidget);
    expect(find.text('1 selected'), findsOneWidget);
  });

  testWidgets('a folder lists its folders above its own photos', (tester) async {
    tallScreen(tester);
    await start(tester, FakeEngine(itemCount: 2000));
    final year = (await engine.subfolders(1, '')).firstWhere((s) => s.name == '2026');
    await openFolder(tester);
    await tap(tester, find.text(year.name));

    final month = (await engine.subfolders(1, year.path)).first.name;
    expect(tester.getTopLeft(tile(month)).dy, lessThan(tester.getTopLeft(find.byType(MediaTile).first).dy));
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

  testWidgets('inside a library folder, a folder is selected to hide it, never removed', (tester) async {
    await start(tester, FakeEngine(itemCount: 2000));
    await openFolder(tester);
    await tap(tester, tile('2026'));
    expect(find.byType(ActionPill), findsNothing);

    final month = (await engine.subfolders(1, '2026')).first;
    await select(tester, month.name);
    expect(find.byTooltip('Remove'), findsNothing);
    await tap(tester, find.byTooltip('Hide'));
    await tap(tester, find.text('On this phone'));
    expect(engine.hiddenSubfolders[1], {month.path});
  });

  Future<void> openCloudFolders(WidgetTester tester, FakeEngine fake) async {
    await start(tester, fake);
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Folders'));
  }

  testWidgets('a folder row says when it was last synced', (tester) async {
    await openCloudFolders(tester, FakeEngine(itemCount: 2000));

    expect(find.text('Synced 3h ago'), findsOneWidget);
  });

  testWidgets('a folder is added to the account chosen for it', (tester) async {
    final fake = FakeEngine(itemCount: 2000)..signInGives = const SignedIn('work@example.com');
    await openCloudFolders(tester, fake);
    await tap(tester, find.byTooltip('Add a folder'));
    await tap(tester, find.text('Google Drive'));
    await tap(tester, find.text('Add account'));
    await tap(tester, find.text('Backups'));
    await tap(tester, find.text('Add this folder'));

    expect(
      {for (final f in await engine.libraryFolders()) f.name: f.account},
      {'Library': FakeEngine.userEmail, 'Backups': 'work@example.com'},
    );
  });

  testWidgets('a signed-out account can be removed with its folders, once agreed', (tester) async {
    await openCloudFolders(tester, FakeEngine(itemCount: 2000));
    await tap(tester, find.byTooltip('More'));
    expect(find.text('Remove account'), findsNothing, reason: 'signed in, it only signs out');
    await tap(tester, find.text('Sign out'));

    await tap(tester, find.byTooltip('More'));
    await tap(tester, find.text('Remove account'));
    expect(await engine.libraryFolders(), isNotEmpty);

    await tap(tester, find.descendant(of: find.byType(AlertDialog), matching: find.text('Remove account')));
    expect(await engine.libraryFolders(), isEmpty);
    expect(await engine.accounts(), isEmpty);
  });

  testWidgets('an account shows its Google picture', (tester) async {
    final fake = FakeEngine(itemCount: 2000);
    fake.accountPhotos[FakeEngine.userEmail] = '/photos/user';
    await openCloudFolders(tester, fake);

    final picture = tester.widget<Image>(find.descendant(of: find.byType(AccountAvatar), matching: find.byType(Image)));
    expect((picture.image as FileImage).file.path, '/photos/user');
  });

  testWidgets('an open folder lists the subfolders its first index finds', (tester) async {
    final fake = _FillingFolders(itemCount: 2000);
    await openCloudFolders(tester, fake);
    await tap(tester, find.text('Library').last);
    expect(find.text('2026'), findsNothing);

    fake.indexed = true;
    fake.setStatus(const LibraryStatus(state: SyncState.upToDate, libraryGeneration: 7));
    await tester.pumpAndSettle();
    expect(find.text('2026'), findsWidgets);
  });

  testWidgets('the back gesture shows the folder a folder was opened from, and goes back to it', (tester) async {
    Future<void> gesture(String method, [double? progress]) =>
        tester.binding.defaultBinaryMessenger.handlePlatformMessage(
          'flutter/backgesture',
          const StandardMethodCodec().encodeMethodCall(
            MethodCall(
              method,
              progress == null
                  ? null
                  : {
                      'touchOffset': [5.0, 300.0],
                      'progress': progress,
                      'swipeEdge': 0,
                    },
            ),
          ),
          (_) {},
        );
    await openCloudFolders(tester, FakeEngine(itemCount: 2000));
    await tap(tester, find.text('Library').last);
    final card = find.byType(FolderTile).first;
    final name = tester.widget<FolderTile>(card).folder.name;
    await tap(tester, card);
    expect(find.descendant(of: find.byType(AppBar), matching: find.text(name)), findsOneWidget);

    await gesture('startBackGesture', 0);
    await gesture('updateBackGestureProgress', 0.5);
    await tester.pump();
    expect(find.byType(FolderTile), findsWidgets, reason: 'the folder it came from shows behind it');
    await gesture('commitBackGesture');
    await tester.pumpAndSettle();
    expect(find.descendant(of: find.byType(AppBar), matching: find.text(name)), findsNothing);
  });

  testWidgets('a signed-out account keeps its folders, and signs in from one of them', (tester) async {
    await openCloudFolders(tester, FakeEngine(itemCount: 2000));
    await tap(tester, find.byTooltip('More'));
    await tap(tester, find.text('Sign out'));
    expect(find.text('Signed out'), findsOneWidget);

    await tap(tester, find.text('Library').last);
    await tap(tester, find.byTooltip('Sign in'));
    expect((await engine.accounts()).single.signedIn, isTrue);
  });

  testWidgets('another config opens an encrypted folder only when it fits', (tester) async {
    await openCloudFolders(tester, FakeEngine(itemCount: 2000)..replaceGives = const CryptDoesNotOpen());
    await tap(tester, find.text('Library').last);
    await tap(tester, find.byTooltip('Info'));
    await tap(tester, find.text('Encryption'));

    expect(find.textContaining("doesn't open the files in Library"), findsOneWidget);
  });

  testWidgets('a folder row shows how far reading its details has come', (tester) async {
    final fake = FakeEngine(itemCount: 2000);
    fake.setFolderScan(1, ScanComplete(DateTime.now()), awaitingDetails: 500);
    await openCloudFolders(tester, fake);

    expect(find.text('Reading 75%'), findsOneWidget);
  });

  testWidgets('a folder Drive no longer opens leads to reconnecting it', (tester) async {
    final fake = FakeEngine(itemCount: 2000);
    fake.setFolderScan(1, const ScanListing(waitingFor: Cause.noPermission));
    await openCloudFolders(tester, fake);
    await tap(tester, find.text('Library').last);
    await tap(tester, find.byTooltip('Reconnect'));

    expect(find.byWidgetPredicate((w) => w is AddFolderPage && w.reconnect == 1), findsOneWidget);
  });

  testWidgets('gone files selected and deleted leave the list; the others stay', (tester) async {
    await start(tester, FakeEngine(itemCount: 2000));
    await tap(tester, find.bySemanticsLabel('Library'));
    await tap(tester, find.text('Library health'));
    await tester.scrollUntilVisible(find.text('Gone from Drive'), 200, scrollable: find.byType(Scrollable).last);
    await tap(tester, find.text('Gone from Drive'));
    await tester.longPress(find.text('IMG_0412.jpg'));
    await tester.pumpAndSettle();
    await tap(tester, find.byTooltip('Delete from this phone'));
    await tap(tester, find.text('Delete'));

    expect(find.text('IMG_0412.jpg'), findsNothing);
    expect(find.text('IMG_0413.jpg'), findsOneWidget);
  });
}

class _FillingFolders extends FakeEngine {
  _FillingFolders({required super.itemCount});

  bool indexed = false;

  @override
  Future<List<Subfolder>> subfolders(int folderId, String path) async =>
      indexed ? super.subfolders(folderId, path) : const [];
}

class _FailingFolders extends FakeEngine {
  _FailingFolders({required super.itemCount});

  @override
  Future<ShowSubfolderResult> showSubfolder(
    int folderId,
    String path, {
    required bool shown,
    bool everywhere = false,
  }) => throw PlatformException(code: 'io');
}

Future<int> _shown(FakeEngine engine) async => (await engine.days(timelineScope)).fold<int>(0, (n, d) => n + d.count);
