// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/browse/item_tile.dart';
import 'package:light_view/engine/engine_api.g.dart';
import 'package:light_view/search/search_page.dart';

/// Records searches and answers each with one video.
class _FakeApi extends EngineHostApi {
  final searches = <SearchMessage>[];

  @override
  Future<List<ItemMessage>> search(SearchMessage query) async {
    searches.add(query);
    return [
      ItemMessage(
        id: 'v1',
        isVideo: true,
        localDateTimeMillis: 0,
        name: 'clip.mp4',
        isMotionPhoto: false,
        isLivePhoto: false,
        isFavorite: false,
        markable: true,
      ),
    ];
  }

  @override
  Future<void> requestVisible(List<String> ids) async {}
}

void main() {
  testWidgets('a filter searches once applied and shows the results under the chips', (tester) async {
    final api = _FakeApi();
    await tester.pumpWidget(
      MaterialApp(
        home: SearchPage(api: api, statusStream: const Stream.empty()),
      ),
    );
    await tester.enterText(find.byType(TextField), 'goa');
    await tester.testTextInput.receiveAction(TextInputAction.search);
    await tester.pumpAndSettle();

    await tester.tap(find.text('Media type'));
    await tester.pumpAndSettle();
    await tester.tap(find.text('Videos'));
    await tester.tap(find.text('Motion photos'));
    await tester.tap(find.text('Apply'));
    await tester.pumpAndSettle();

    expect(api.searches.last.text, 'goa');
    expect(api.searches.last.mediaTypes, [MediaType.video, MediaType.motionPhoto]);
    expect(find.byWidgetPredicate((w) => w is ItemTile && w.item?.name == 'clip.mp4'), findsOneWidget);
    // The chip now shows its value.
    expect(find.text('Videos +1'), findsOneWidget);
  });
}
