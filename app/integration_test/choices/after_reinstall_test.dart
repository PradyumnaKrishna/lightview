// SPDX-License-Identifier: GPL-3.0-or-later
//
// Step 3 of the choices check (see common.dart): on a cleared app, importing the
// export restores every choice, including for files indexed only after the import.

import 'package:flutter/foundation.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';

import 'common.dart';

void main() {
  IntegrationTestWidgetsFlutterBinding.ensureInitialized();
  listenToStatus();

  testWidgets('choices come back from an export after a reinstall', (tester) async {
    await start(tester);
    // Imported first thing: nothing is indexed yet.
    final counts = await debug.invokeMethod<String>('importFile', {'path': 'choices.json'});
    debugPrint('import: matched,waiting = $counts');
    await indexFixtures(tester);

    await expectChoices();
  });
}
