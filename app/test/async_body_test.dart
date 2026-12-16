// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/l10n/l10n.dart';
import 'package:light_view/ui/components/async_body.dart';
import 'package:light_view/ui/theme.dart';

void main() {
  testWidgets('a page that fails to load keeps the engine\'s error to itself', (tester) async {
    await tester.pumpWidget(
      MaterialApp(
        localizationsDelegates: AppLocalizations.localizationsDelegates,
        supportedLocales: AppLocalizations.supportedLocales,
        theme: appTheme(Brightness.light),
        home: Scaffold(
          body: AsyncBody(
            values: [
              AsyncError(
                PlatformException(code: 'IllegalStateException', message: 'catalog.db is locked'),
                StackTrace.empty,
              ),
            ],
            onRetry: () {},
            builder: (_) => const SizedBox(),
          ),
        ),
      ),
    );

    expect(find.text('Couldn\'t load this'), findsOneWidget);
    expect(find.textContaining('catalog.db'), findsNothing);
  });
}
