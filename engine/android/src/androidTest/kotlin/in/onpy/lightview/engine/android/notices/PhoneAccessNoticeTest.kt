// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.notices

import android.Manifest
import android.app.NotificationManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.source.SourceError
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals

@RunWith(AndroidJUnit4::class)
class PhoneAccessNoticeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val notice = PhoneAccessNotice(context)

    @Before
    fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry
                .getInstrumentation()
                .uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        assumeTrue(NotificationManagerCompat.from(context).areNotificationsEnabled())
        notice.show(null)
    }

    @After
    fun clear() = notice.show(null)

    // Android posts and cancels a moment after the call returns.
    private fun shown(): Int {
        Thread.sleep(SETTLE_MS)
        return manager.activeNotifications.count { it.id == Notifications.PHONE_ACCESS }
    }

    @Test
    fun postedOnceKeptOnAnotherErrorClearedThenPostedAgain() {
        notice.show(SourceError.PermissionRevoked)
        assertEquals(1, shown())

        notice.show(SourceError.Unavailable)
        assertEquals(1, shown())

        // Dismissed by the user: the same condition doesn't post it again.
        manager.cancel(Notifications.PHONE_ACCESS)
        notice.show(SourceError.PermissionRevoked)
        assertEquals(0, shown())

        notice.show(null)
        notice.show(SourceError.PermissionRevoked)
        assertEquals(1, shown())
    }

    private companion object {
        const val SETTLE_MS = 500L
    }
}
