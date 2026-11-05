// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/infrastructure/engine/fake_engine.dart';
import 'package:light_view/main.dart';
import 'package:light_view/presentation/pages/kit/kit_page.dart';
import 'package:light_view/presentation/pages/library_page.dart';
import 'package:light_view/presentation/pages/photos_page.dart';

void main() {
  Future<void> tapTab(WidgetTester tester, String label) async {
    await tester.tap(find.bySemanticsLabel(label));
    await tester.pumpAndSettle();
  }

  testWidgets('the nav pill switches tabs, and each tab keeps its state', (tester) async {
    await tester.pumpWidget(ProviderScope(overrides: FakeEngine().overrides, child: const LightViewApp()));
    await tester.pumpAndSettle();
    expect(find.byType(PhotosPage), findsOneWidget);

    await tapTab(tester, 'Library');
    expect(find.byType(LibraryPage), findsOneWidget);

    await tester.scrollUntilVisible(find.text('Components'), 200);
    await tester.tap(find.text('Components'));
    await tester.pumpAndSettle();
    expect(find.byType(KitPage), findsOneWidget);
    await tester.pageBack();
    await tester.pumpAndSettle();

    await tapTab(tester, 'Photos');
    expect(find.byType(PhotosPage), findsOneWidget);
    expect(find.byType(LibraryPage, skipOffstage: false), findsOneWidget, reason: 'the Library tab keeps its state');
  });
}
