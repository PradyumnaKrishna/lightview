// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview

import androidx.test.rule.ActivityTestRule
import dev.flutter.plugins.integration_test.FlutterTestRunner
import org.junit.Rule
import org.junit.runner.RunWith

/**
 * Runs the Dart integration tests (`app/integration_test/`) as an instrumentation
 * test, the integration_test package's documented way for Android devices. Unlike
 * `flutter test integration_test`, it needs no debug connection from the computer,
 * which wireless adb does not keep up. Run from `app/android`:
 *
 *   ./gradlew app:connectedDebugAndroidTest -Ptarget=`pwd`/../integration_test/previews_test.dart
 */
@RunWith(FlutterTestRunner::class)
class MainActivityTest {
    @Rule
    @JvmField
    val rule: ActivityTestRule<MainActivity> = ActivityTestRule(MainActivity::class.java, true, false)
}
