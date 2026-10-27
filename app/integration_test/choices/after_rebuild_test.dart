// SPDX-License-Identifier: GPL-3.0-or-later
//
// Step 2 of the choices check (see common.dart): after an app restart with the
// catalog deleted, re-adding the folder finds every choice again.

import 'package:flutter_test/flutter_test.dart';
import 'package:integration_test/integration_test.dart';

import 'common.dart';

void main() {
  IntegrationTestWidgetsFlutterBinding.ensureInitialized();
  listenToStatus();

  testWidgets('choices survive a restart and a catalog rebuild', (tester) async {
    await start(tester);
    expect(latest!.folders, isEmpty, reason: 'the catalog was deleted');
    await indexFixtures(tester);

    await expectChoices();
  });
}
