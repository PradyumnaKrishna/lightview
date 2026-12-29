// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/domain/models/item_details.dart';
import 'package:light_view/domain/models/opened.dart';
import 'package:light_view/domain/models/scope.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/l10n/l10n.dart';
import 'package:light_view/presentation/search/search_page.dart';
import 'package:light_view/presentation/viewer/details/details_panel.dart';
import 'package:light_view/presentation/viewer/viewer_page.dart';
import 'package:light_view/presentation/viewer/widgets/asset_page.dart';
import 'package:light_view/presentation/viewer/widgets/download_pill.dart';
import 'package:light_view/presentation/viewer/widgets/video_view.dart';
import 'package:light_view/presentation/viewer/widgets/viewer_bottom_bar.dart';
import 'package:light_view/presentation/viewer/widgets/zoomable_image.dart';
import 'package:light_view/providers/engine_providers.dart';
import 'package:light_view/ui/components/media_tile.dart';
import 'package:light_view/ui/components/toast_box.dart';
import 'package:light_view/ui/theme.dart';
import 'package:video_player_platform_interface/video_player_platform_interface.dart';

import 'pump_app.dart';

void main() {
  testWidgets('a video the phone has no decoder for says so; only one that failed to load offers to try again', (
    tester,
  ) async {
    final platform = VideoPlayerPlatform.instance;
    addTearDown(() => VideoPlayerPlatform.instance = platform);
    Future<void> openFailing(String error) async {
      VideoPlayerPlatform.instance = _FailingPlayer('Video player had error $error');
      await tester.pumpWidget(
        MaterialApp(
          theme: appTheme(Brightness.dark),
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          home: VideoView(key: ValueKey(error), uri: 'content://video', controlsVisible: true),
        ),
      );
      await tester.pumpAndSettle();
    }

    await openFailing(
      'ExoPlaybackException: MediaCodecVideoRenderer error, index=0, format_supported=NO_UNSUPPORTED_TYPE',
    );
    expect(find.text('This phone can\'t play this video.'), findsOneWidget);
    expect(find.text('Try again'), findsNothing);

    await openFailing('ExoPlaybackException: Source error');
    expect(find.text('Try again'), findsOneWidget);
  });

  testWidgets('a tile opens the viewer there; it pages sideways and closes on a swipe down', (tester) async {
    await pumpApp(tester, FakeEngine(itemCount: 2000));
    await tester.pumpAndSettle();
    final id = _idAt(tester, 1);

    await tester.tap(find.byType(MediaTile).at(1));
    await tester.pumpAndSettle();
    expect(_shown(tester), id);

    await tester.fling(find.byType(PageView), const Offset(-400, 0), 1500);
    await tester.pumpAndSettle();
    expect(_shown(tester), isNot(id));

    await tester.drag(find.byType(PageView), const Offset(0, 300));
    await tester.pumpAndSettle();
    expect(find.byType(ViewerPage), findsNothing);
  });

  testWidgets('the photo shown stays shown when newer items arrive', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
    final id = _idAt(tester, 1);
    await tester.tap(find.byType(MediaTile).at(1));
    await tester.pumpAndSettle();

    engine.addNewer(3);
    await tester.pumpAndSettle();

    expect(_shown(tester), id);
  });

  testWidgets('the photos either side are readied without a download; only the one shown fetches', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
    final (before, shown, after) = (_idAt(tester, 0), _idAt(tester, 1), _idAt(tester, 2));

    await tester.tap(find.byType(MediaTile).at(1));
    await tester.pumpAndSettle();

    expect(engine.fetched, [shown]);
    expect(engine.readied, containsAll([before, after]));
  });

  testWidgets('after a double-tap zoom, a drag pans instead of paging', (tester) async {
    await pumpApp(tester, FakeEngine(itemCount: 2000));
    await tester.pumpAndSettle();
    final id = _idAt(tester, 1);
    await tester.tap(find.byType(MediaTile).at(1));
    await tester.pumpAndSettle();
    final centre = tester.getCenter(find.byType(PageView));

    await tester.tapAt(centre);
    await tester.pump(const Duration(milliseconds: 50));
    await tester.tapAt(centre);
    await tester.pumpAndSettle();
    Offset photo() => tester.getTopLeft(
      find.byWidget(tester.widget<ZoomableImage>(find.byType(ZoomableImage).hitTestable().first).child),
    );
    final before = photo();
    final finger = await tester.startGesture(centre);
    for (var i = 0; i < 10; i++) {
      await finger.moveBy(const Offset(-20, 0));
      await tester.pump(const Duration(milliseconds: 16));
    }
    await finger.up();
    await tester.pumpAndSettle();

    expect(photo(), isNot(before), reason: 'the photo moved');
    expect(_shown(tester), id, reason: 'still on the same page');
  });

  testWidgets('Repair runs the free repair, leaving the download to the user', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();

    await tester.tap(find.text('More'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Repair'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Run'));
    await tester.pumpAndSettle();
    expect(engine.repaired, {'rederive'});
  });

  testWidgets('the actions that don\'t fit the bar wait under More; a wide bar holds Original and Info', (
    tester,
  ) async {
    tester.view.devicePixelRatio = 1;
    addTearDown(tester.view.reset);
    Finder inBar(String label) => find.descendant(of: find.byType(ViewerBottomBar), matching: find.text(label));
    Future<void> open(double width) async {
      tester.view.physicalSize = Size(width, 800);
      await pumpApp(tester, FakeEngine(itemCount: 2000), key: UniqueKey());
      await tester.pumpAndSettle();
      await tester.tap(find.byType(MediaTile).first);
      await tester.pumpAndSettle();
    }

    await open(360);
    expect(inBar('Info'), findsNothing);
    await tester.tap(inBar('More'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Info'));
    await tester.pumpAndSettle();
    expect(find.byType(DetailsPanel), findsOneWidget);

    await open(800);
    expect(inBar('Original'), findsOneWidget);
    expect(inBar('Info'), findsOneWidget);
    expect(inBar('Download'), findsNothing, reason: 'Download waits under More');
  });

  testWidgets('a wide window shows the details beside the photo, and turned upright, over it', (tester) async {
    tester.view
      ..devicePixelRatio = 1
      ..physicalSize = const Size(1000, 600);
    addTearDown(tester.view.reset);
    final info = find.descendant(of: find.byType(ViewerBottomBar), matching: find.text('Info'));
    await pumpApp(tester, FakeEngine(itemCount: 2000));
    await tester.pumpAndSettle();
    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();
    await tester.tap(info);
    await tester.pumpAndSettle();
    expect(tester.getRect(find.byType(PageView)).right, tester.getRect(find.byType(DetailsSide)).left);

    tester.view.physicalSize = const Size(600, 1000);
    await tester.pumpAndSettle();
    expect(tester.getSize(find.byType(PageView)).width, 600);
    expect(find.byType(DetailsPanel), findsOneWidget);
    await tester.binding.handlePopRoute();
    await tester.pumpAndSettle();
    expect(find.byType(DetailsPanel), findsNothing);

    tester.view.physicalSize = const Size(1000, 600);
    await tester.pumpAndSettle();
    await tester.tap(info);
    await tester.pumpAndSettle();
    await tester.tap(info);
    await tester.pumpAndSettle();
    expect(find.byType(DetailsSide), findsNothing);
    expect(tester.getSize(find.byType(PageView)).width, 1000);
  });

  testWidgets('a favorite set in the viewer is kept when it closes, unless Undo took it back', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
    final id = _firstId(tester);
    Future<bool> favorite() async => (await engine.open(id, fetch: false)).details!.isFavorite;
    final was = await favorite();
    Future<void> favoriteThenClose({required bool undo}) async {
      await tester.tap(find.byType(MediaTile).first);
      await tester.pumpAndSettle();
      await tester.tap(find.byTooltip('Favorite'));
      await tester.pumpAndSettle();
      // Shown by the shell's scaffold too, under the viewer; the viewer's is on top.
      if (undo) await tester.tap(find.text('Undo').last);
      await tester.drag(find.byType(PageView), const Offset(0, 300));
      await tester.pumpAndSettle();
    }

    await favoriteThenClose(undo: true);
    expect(await favorite(), was);

    await favoriteThenClose(undo: false);
    expect(await favorite(), !was);

    // Applied as the viewer closed, the mark is taken back there.
    await tester.tap(find.text('Undo').last);
    await tester.pumpAndSettle();
    expect(await favorite(), was);
  });

  testWidgets('a favorite set in the viewer is kept once the app is hidden, with the viewer still open', (
    tester,
  ) async {
    final engine = FakeEngine(itemCount: 2000);
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
    final id = _firstId(tester);
    Future<bool> favorite() async => (await engine.open(id, fetch: false)).details!.isFavorite;
    final was = await favorite();
    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();
    await tester.tap(find.byTooltip('Favorite'));
    await tester.pumpAndSettle();

    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.inactive);
    tester.binding.handleAppLifecycleStateChanged(AppLifecycleState.hidden);
    await tester.pumpAndSettle();

    expect(await favorite(), !was);
    expect(find.byType(ViewerPage), findsOneWidget);
  });

  test('a photo zooms on to 1.5 screen pixels per image pixel, and at least 2.5×', () {
    const box = Size(400, 800);
    expect(ZoomableImage.maxScale(box: box, image: const Size(1440, 1080), devicePixelRatio: 3), 2.5);
    expect(ZoomableImage.maxScale(box: box, image: const Size(4000, 3000), devicePixelRatio: 3), closeTo(5, 1e-9));
  });

  testWidgets('a swipe up shows what is known about the item', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
    final details = (await engine.open(_firstId(tester), fetch: false)).details!;
    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();

    await tester.drag(find.byType(PageView), const Offset(0, -300));
    await tester.pumpAndSettle();

    final library = (await engine.libraryFolders()).first.name;
    final path = '$library/${details.folderPath}/${details.name}';
    expect(find.descendant(of: find.byType(DetailsPanel), matching: find.text(path)), findsOneWidget);
  });

  testWidgets('the place in the details searches for photos taken there', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
    final place = (await engine.open(_firstId(tester), fetch: false)).details!.place!;
    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();
    await tester.drag(find.byType(PageView), const Offset(0, -300));
    await tester.pumpAndSettle();

    final row = find.descendant(of: find.byType(DetailsPanel), matching: find.textContaining(place.city));
    await tester.ensureVisible(row);
    await tester.pumpAndSettle();
    await tester.tap(row);
    await tester.pumpAndSettle();

    expect(find.descendant(of: find.byType(SearchPage), matching: find.text(place.city)), findsOneWidget);
  });

  testWidgets('the top bar stays at the top while the details show', (tester) async {
    tester.view.padding = const FakeViewPadding(top: 72);
    addTearDown(tester.view.reset);
    await pumpApp(tester, FakeEngine(itemCount: 2000));
    await tester.pumpAndSettle();
    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();
    final back = find.byTooltip('Back');
    final top = tester.getTopLeft(back).dy;

    await tester.drag(find.byType(PageView), const Offset(0, -300));
    await tester.pumpAndSettle();

    expect(tester.getTopLeft(back).dy, top);
  });

  testWidgets('opening and closing the details keeps the photo swiped to', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
    await tester.tap(find.byType(MediaTile).at(1));
    await tester.pumpAndSettle();
    await tester.fling(find.byType(PageView), const Offset(-400, 0), 1500);
    await tester.pumpAndSettle();
    final swipedTo = _shown(tester);

    await tester.drag(find.byType(PageView), const Offset(0, -300));
    await tester.pumpAndSettle();
    await tester.binding.handlePopRoute();
    await tester.pumpAndSettle();

    expect(_shown(tester), swipedTo);
  });

  testWidgets('back closes the details panel first, and then the viewer', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();
    await tester.drag(find.byType(PageView), const Offset(0, -300));
    await tester.pumpAndSettle();

    await tester.binding.handlePopRoute();
    await tester.pumpAndSettle();
    expect(find.byType(DetailsPanel), findsNothing);
    expect(find.byType(PageView), findsOneWidget);

    await tester.binding.handlePopRoute();
    await tester.pumpAndSettle();
    expect(find.byType(PageView), findsNothing);
  });

  testWidgets('a swipe down on the photo closes the details first, and then the viewer', (tester) async {
    await pumpApp(tester, FakeEngine(itemCount: 2000));
    await tester.pumpAndSettle();
    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();
    await tester.drag(find.byType(PageView), const Offset(0, -300));
    await tester.pumpAndSettle();

    final photo = tester.getRect(find.byType(PageView));
    await tester.dragFrom(photo.center, const Offset(0, 200));
    await tester.pumpAndSettle();
    expect(find.byType(DetailsPanel), findsNothing);
    expect(find.byType(PageView), findsOneWidget);

    await tester.drag(find.byType(PageView), const Offset(0, 300));
    await tester.pumpAndSettle();
    expect(find.byType(PageView), findsNothing);
  });

  testWidgets('dragging the details down holds the photos still, even on a slant', (tester) async {
    await pumpApp(tester, FakeEngine(itemCount: 2000));
    await tester.pumpAndSettle();
    await tester.tap(find.byType(MediaTile).at(1));
    await tester.pumpAndSettle();
    final id = _shown(tester);
    await tester.drag(find.byType(PageView), const Offset(0, -300));
    await tester.pumpAndSettle();

    final gesture = await tester.startGesture(tester.getRect(find.byType(PageView)).topCenter + const Offset(0, 120));
    await gesture.moveBy(const Offset(-12, 15));
    await tester.pump();
    // Small steps, as a finger moves: the pages' drag claims the gesture before the photo's pan.
    for (var i = 0; i < 60; i++) {
      await gesture.moveBy(const Offset(-5, 1));
      await tester.pump();
    }
    await gesture.up();
    await tester.pumpAndSettle();

    expect(_shown(tester), id);
  });

  testWidgets('an item whose details couldn\'t be read says so in its details', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
    engine.unreadable[_firstId(tester)] = UnreadableCause.unknownFormat;
    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();

    await tester.drag(find.byType(PageView), const Offset(0, -300));
    await tester.pumpAndSettle();
    final warning = find.descendant(of: find.byType(DetailsPanel), matching: find.byIcon(Icons.warning_amber));
    // The sheet's list builds rows as they scroll in; the warning is its last.
    await tester.scrollUntilVisible(
      warning,
      200,
      scrollable: find.descendant(of: find.byType(DetailsPanel), matching: find.byType(Scrollable)).first,
    );

    expect(warning, findsOneWidget);
  });

  testWidgets('zoomed in all the way, the original is offered with its size, and asking downloads it', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
    final id = _firstId(tester);
    engine.opened[id] = const OpenedPhoto(path: '/none.jpg', width: 1440, height: 1080, originalBytes: 6200000);
    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();
    final offer = find.textContaining('6.2 MB');
    expect(offer, findsNothing);

    final centre = tester.getCenter(find.byType(PageView));
    await tester.tapAt(centre);
    await tester.pump(const Duration(milliseconds: 50));
    await tester.tapAt(centre);
    await tester.pumpAndSettle();
    await tester.tap(offer);
    await tester.pump();

    expect(engine.originalsAsked, [id]);
  });

  testWidgets('an item still being indexed can\'t be marked yet, and says so', (tester) async {
    final engine = FakeEngine(itemCount: 2000);
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
    final id = _firstId(tester);
    engine.unread(id);
    // Afresh, so the timeline loads the item as it is now.
    await pumpApp(tester, engine, key: UniqueKey());
    await tester.pumpAndSettle();
    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();

    await tester.tap(find.text('Archive'));
    await tester.pump();

    expect(find.byType(ToastBox), findsOneWidget);
    expect((await engine.open(id, fetch: false)).details!.isArchived, isFalse);
  });

  testWidgets('sharing an original from the viewer shows its download in one place, the pill', (tester) async {
    final engine = FakeEngine(itemCount: 2000)..holdExports = Completer();
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
    await tester.tap(find.byType(MediaTile).first);
    await tester.pumpAndSettle();

    await tester.tap(find.text('Share'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Share original'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 300));

    expect(find.byType(DownloadPill), findsOneWidget);
    expect(find.byType(ToastBox), findsOneWidget, reason: 'the pill\'s own, no second toast over it');
    engine.holdExports!.complete();
    await tester.pumpAndSettle();
    expect(find.byType(DownloadPill), findsNothing);
  });

  testWidgets('sharing a selection\'s originals shows the download, and Stop ends it', (tester) async {
    final engine = FakeEngine(itemCount: 2000)
      ..holdExports = Completer()
      ..exporting = (saving: false, file: 1, files: 1, bytes: 1 << 20, totalBytes: 4 << 20);
    await pumpApp(tester, engine);
    await tester.pumpAndSettle();
    await tester.longPress(find.byType(MediaTile).first);
    await tester.pumpAndSettle();

    await tester.tap(find.text('Share'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Share original'));
    await tester.pump();
    await tester.pump(const Duration(milliseconds: 600));

    expect(find.byType(ToastBox), findsOneWidget);
    await tester.tap(find.text('Stop'));
    await tester.pumpAndSettle();
    expect(engine.exportCancelled, isTrue);
    expect(find.byType(ToastBox), findsNothing);
  });

  testWidgets('a phone photo opened on its own shows Trash and omits cloud actions', (tester) async {
    final engine = FakeEngine(itemCount: 20)..putOnPhone(1);
    final id = (await engine.itemsBetween(timelineScope, DateTime.utc(2000), DateTime.utc(2100))).first.id;

    await tester.pumpWidget(
      ProviderScope(
        overrides: fakeEngineOverrides(engine),
        child: MaterialApp(
          theme: appTheme(Brightness.light),
          localizationsDelegates: AppLocalizations.localizationsDelegates,
          supportedLocales: AppLocalizations.supportedLocales,
          home: ViewerPage.single(id: id),
        ),
      ),
    );
    await tester.pumpAndSettle();

    expect(find.text('Trash'), findsOneWidget);
    expect(find.text('Archive'), findsNothing);
    expect(find.text('Original'), findsNothing);
    expect(find.text('Download'), findsNothing);
    expect(find.text('Repair'), findsNothing);
    expect(find.text('More'), findsNothing);
  });
}

String _idAt(WidgetTester tester, int index) =>
    (tester.widget<MediaTile>(find.byType(MediaTile).at(index)).heroTag! as String).substring('item:'.length);

String _firstId(WidgetTester tester) => _idAt(tester, 0);

String _shown(WidgetTester tester) => tester.widget<AssetPage>(find.byType(AssetPage).hitTestable().first).item.id;

class _FailingPlayer extends VideoPlayerPlatform {
  _FailingPlayer(this.message);

  final String message;

  @override
  Future<void> init() async {}

  @override
  Future<int?> createWithOptions(VideoCreationOptions options) async => 1;

  @override
  Stream<VideoEvent> videoEventsFor(int playerId) =>
      Stream.error(PlatformException(code: 'VideoError', message: message));

  @override
  Future<void> dispose(int playerId) async {}
}
