// SPDX-License-Identifier: GPL-3.0-or-later
//
// Host side of `flutter drive` for the integration tests, which connects to the app
// over the VM service (as `watchPerformance` needs) and writes reported data, such as
// frame timings, to build/integration_response_data.json. `flutter drive` uninstalls
// the app afterwards, deleting all its data: use the emulator, never a device in use.
//
//   flutter drive --profile --driver=test_driver/integration_test.dart \
//     --target=integration_test/timeline_scroll_test.dart -d <device>

import 'package:integration_test/integration_test_driver.dart';

Future<void> main() => integrationDriver();
