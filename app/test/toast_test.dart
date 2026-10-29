// SPDX-License-Identifier: GPL-3.0-or-later
import 'package:flutter/material.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:light_view/common/toast.dart';

void main() {
  testWidgets('a new toast replaces the one showing', (tester) async {
    await tester.pumpWidget(
      MaterialApp(
        home: Builder(
          builder: (context) => Column(
            children: [
              TextButton(onPressed: () => showToast(context, 'First'), child: const Text('one')),
              TextButton(onPressed: () => showToast(context, 'Second'), child: const Text('two')),
            ],
          ),
        ),
      ),
    );

    await tester.tap(find.text('one'));
    await tester.pump();
    await tester.tap(find.text('two'));
    await tester.pump();

    expect(find.text('First'), findsNothing);
    expect(find.text('Second'), findsOneWidget);
    await tester.pump(const Duration(seconds: 4)); // let the second one go
  });
}
