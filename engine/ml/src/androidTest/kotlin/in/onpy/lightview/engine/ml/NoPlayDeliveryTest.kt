// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

import android.content.pm.PackageManager
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

class NoPlayDeliveryTest {
    @Test
    fun liteRtBringsNeitherPlaysDeliveryNorItsWorkManager() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val services =
            context.packageManager
                .getPackageInfo(context.packageName, PackageManager.GET_SERVICES)
                .services
                .orEmpty()
                .map { it.name }

        assertEquals(
            emptyList<String>(),
            services.filter { it.startsWith("com.google.android.play.") || it.startsWith("androidx.work.") },
        )
    }
}
