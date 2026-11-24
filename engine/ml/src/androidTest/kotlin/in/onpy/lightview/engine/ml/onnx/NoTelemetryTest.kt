// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml.onnx

import android.content.pm.PackageManager
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

class NoTelemetryTest {
    @Test
    fun onnxRuntimesTelemetryProviderIsNotInTheApp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val providers =
            context.packageManager
                .getPackageInfo(context.packageName, PackageManager.GET_PROVIDERS)
                .providers
                .orEmpty()
                .map { it.name }

        assertEquals(emptyList<String>(), providers.filter { it.contains("onnxruntime", ignoreCase = true) })
    }
}
