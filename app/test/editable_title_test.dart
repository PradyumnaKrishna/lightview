// SPDX-License-Identifier: GPL-3.0-or-later
import 'dart:async';

import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/l10n/l10n.dart';
import 'package:light_view/ui/components/editable_title.dart';

void main() {
  testWidgets('a title saved shows the new text until the save ends, then what it was given', (tester) async {
    final saving = Completer<void>();
    await tester.pumpWidget(
      MaterialApp(
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        home: Scaffold(
          body: EditableTitle(value: 'Asha', placeholder: 'Add a name', style: null, onSave: (_) => saving.future),
        ),
      ),
    );

    await tester.tap(find.text('Asha'));
    await tester.pumpAndSettle();
    await tester.enterText(find.byType(TextField), 'Asha K');
    await tester.testTextInput.receiveAction(TextInputAction.done);
    await tester.pumpAndSettle();
    final whileSaving = find.text('Asha K').evaluate().length;
    saving.complete();
    await tester.pumpAndSettle();

    expect(whileSaving, 1);
    // Refused: the value it was given never changed.
    expect(find.text('Asha'), findsOneWidget);
  });
}
