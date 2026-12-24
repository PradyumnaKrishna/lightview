// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.work

import `in`.onpy.lightview.engine.IdleScheduler

/** A job started in the test's process would find no engine there. */
object NoJobs : IdleScheduler(), BackgroundJobs {
    override fun start(bytes: Long) = Unit
}
