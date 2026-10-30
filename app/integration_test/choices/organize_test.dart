// SPDX-License-Identifier: GPL-3.0-or-later
//
// Step 1 of the choices check (see common.dart): choices made in the app survive
// a rescan and a moved file, then are exported.

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';
import 'package:light_view/browse/item_tile.dart';
import 'package:light_view/common/nav_pill.dart';
import 'package:light_view/engine/engine_api.g.dart';

import 'common.dart';

void main() {
  IntegrationTestWidgetsFlutterBinding.ensureInitialized();
  listenToStatus();

  testWidgets('choices survive a rescan and a moved file, and export', (tester) async {
    await start(tester);
    await indexFixtures(tester);
    final entry = (await api.folderEntries()).firstWhere((e) => e.path == folder);
    final items = {for (final i in await api.folderItems(entry.folderId, entry.path)) i.name: i.id};

    // The favorite through the app: Library → Folders → folder → viewer → heart.
    await tester.tap(find.descendant(of: find.byType(NavPill), matching: find.text('Library')));
    await until(tester, () => find.text('Folders').evaluate().isNotEmpty);
    await tester.tap(find.text('Folders'));
    await until(tester, () => find.text(folder).evaluate().isNotEmpty);
    await tester.scrollUntilVisible(find.text(folder), 200, scrollable: find.byType(Scrollable).last);
    await tester.tap(find.text(folder));
    final tile = find.byWidgetPredicate((w) => w is ItemTile && w.item?.name == favorite);
    await until(tester, () => tile.evaluate().isNotEmpty);
    await tester.tap(tile);
    await until(tester, () => find.byTooltip('Favorite').evaluate().isNotEmpty);
    await tester.tap(find.byTooltip('Favorite'));
    await until(tester, () => find.byTooltip('Unfavorite').evaluate().isNotEmpty);

    await api.setMark([items[archived]!], MarkKind.archived, true);
    await api.setMark([items[hidden]!], MarkKind.hidden, true);
    final album = await api.createAlbum(albumName);
    await api.addToAlbum(album.albumId!, [items[favorite]!, items[inAlbum]!]);
    await expectChoices();

    await rescan(tester);
    await expectChoices();

    // Moved in the cloud: same file, new folder.
    await debug.invokeMethod<void>('moveFixture', {'from': '$folder/$favorite', 'to': 'generated/moved/$favorite'});
    await rescan(tester);
    await expectChoices();

    final export = await api.exportChoices();
    expect(export.outcome, ExportOutcome.saved);
    debugPrint('exported ${export.marks} marks and ${export.albums} albums to ${export.path}');
  });
}
