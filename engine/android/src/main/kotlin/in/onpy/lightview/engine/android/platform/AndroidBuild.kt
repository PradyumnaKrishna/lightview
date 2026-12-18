// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.platform

import android.content.Context
import android.os.Build
import `in`.onpy.lightview.engine.system.diagnostics.BuildInfo

internal class AndroidBuild(private val context: Context) : BuildInfo {
    private val packageInfo by lazy { context.packageManager.getPackageInfo(context.packageName, 0) }

    override val versionCode: Long get() = packageInfo.longVersionCode

    val versionName: String get() = packageInfo.versionName.orEmpty()

    override val fingerprint: String = Build.FINGERPRINT
}
