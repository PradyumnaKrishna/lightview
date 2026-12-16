// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/ui/components/toast.dart';
import 'package:light_view/ui/theme.dart';

void main() {
  Future<BuildContext> pumpPage(WidgetTester tester) async {
    await tester.pumpWidget(
      MaterialApp(
        theme: appTheme(Brightness.light),
        home: const Scaffold(body: SizedBox()),
      ),
    );
    return tester.element(find.byType(Scaffold));
  }

  testWidgets('a toast with Undo stays longer than a plain one', (tester) async {
    final context = await pumpPage(tester);
    showToast(context, 'Hidden', action: ('Undo', () {}));
    await tester.pump();
    await tester.pump(const Duration(seconds: 5));

    expect(find.text('Undo'), findsOneWidget);
  });

  testWidgets('a newer toast replaces an Undo at once', (tester) async {
    final context = await pumpPage(tester);
    showToast(context, 'Added to favourites', action: ('Undo', () {}));
    await tester.pump();
    showToast(context, 'Removed from favourites', action: ('Undo', () {}));
    await tester.pump();

    expect(find.text('Added to favourites'), findsNothing);
    expect(find.text('Removed from favourites'), findsOneWidget);
    await tester.pumpAndSettle(const Duration(seconds: 7));
  });

  testWidgets('a toast shown while an error is up waits for it, then shows', (tester) async {
    final context = await pumpPage(tester);
    showToast(context, 'Couldn\'t share', kind: ToastKind.error);
    await tester.pump();
    await tester.pump(const Duration(seconds: 1));
    showToast(context, 'Added to favourites');
    await tester.pump();

    expect(find.text('Couldn\'t share'), findsOneWidget);
    await tester.pump(const Duration(seconds: 6));
    await tester.pump();
    expect(find.text('Added to favourites'), findsOneWidget);
    await tester.pumpAndSettle(const Duration(seconds: 4));
  });

  testWidgets('progress shows at once, even over an error', (tester) async {
    final context = await pumpPage(tester);
    final work = Completer<void>();
    showToast(context, 'Couldn\'t share', kind: ToastKind.error);
    await tester.pump();
    showToast(context, 'Preparing 3 to share', until: work.future);
    await tester.pump();

    expect(find.text('Preparing 3 to share'), findsOneWidget);
    work.complete();
    await tester.pumpAndSettle();
  });

  testWidgets('screen readers hear a toast as it shows', (tester) async {
    final semantics = tester.ensureSemantics();
    final context = await pumpPage(tester);
    showToast(context, 'Added to favourites');
    await tester.pumpAndSettle();

    expect(
      tester.getSemantics(find.text('Added to favourites')),
      isSemantics(label: 'Added to favourites', isLiveRegion: true),
    );
    semantics.dispose();
  });
}
