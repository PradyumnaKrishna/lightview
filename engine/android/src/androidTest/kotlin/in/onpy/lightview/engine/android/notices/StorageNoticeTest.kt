// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.notices

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.assertEquals

@RunWith(AndroidJUnit4::class)
class StorageNoticeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val now = Instant.parse("2026-12-29T12:00:00Z")

    @Before
    fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry
                .getInstrumentation()
                .uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        assumeTrue(manager.areNotificationsEnabled())
        clear()
    }

    @After
    fun clear() {
        context
            .getSharedPreferences(StorageNotice.PREFS, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        manager.cancel(Notifications.STORAGE)
    }

    private fun noticeAt(after: Duration) = StorageNotice(context, Clock.fixed(now + after, ZoneOffset.UTC))

    // Android posts and cancels a moment after the call returns.
    private fun title(): String? {
        Thread.sleep(SETTLE_MS)
        return manager.activeNotifications
            .firstOrNull { it.id == Notifications.STORAGE }
            ?.notification
            ?.extras
            ?.getCharSequence(Notification.EXTRA_TITLE)
            ?.toString()
    }

    @Test
    fun spaceThatComesAndGoesAtTheLimitIsToldOnceUntilThereWasRoomForADay() {
        noticeAt(Duration.ZERO).show(true)
        assertEquals("This phone is low on space", title())

        noticeAt(Duration.ofHours(1)).show(false)
        assertEquals(null, title())

        noticeAt(Duration.ofHours(2)).show(true)
        assertEquals(null, title())

        noticeAt(Duration.ofHours(3)).show(false)
        noticeAt(Duration.ofHours(30)).show(true)
        assertEquals("This phone is low on space", title())
    }

    private companion object {
        const val SETTLE_MS = 500L
    }
}
