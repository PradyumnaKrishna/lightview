// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.phone

import android.Manifest
import android.app.NotificationManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.inMemoryDatabases
import `in`.onpy.lightview.engine.android.notices.Notifications
import `in`.onpy.lightview.engine.android.notices.PhoneAccessNotice
import `in`.onpy.lightview.engine.android.platform.SettingsStore
import `in`.onpy.lightview.engine.android.work.Schedule
import `in`.onpy.lightview.engine.library.folders.AddFolderResult
import `in`.onpy.lightview.engine.source.SourceError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertEquals

@RunWith(AndroidJUnit4::class)
class PhoneWatchTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val notice = PhoneAccessNotice(context)
    private lateinit var engine: LightViewEngine

    @Before
    fun setUp() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry
                .getInstrumentation()
                .uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        assumeTrue(NotificationManagerCompat.from(context).areNotificationsEnabled())
        notice.show(null)
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        val settingsFile = File(context.cacheDir, "settings-${System.nanoTime()}.preferences_pb")
        engine =
            LightViewEngine(
                databases = inMemoryDatabases(context),
                context = context,
                settingsStore =
                    SettingsStore(
                        PreferenceDataStoreFactory.create(
                            scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
                            produceFile = { settingsFile },
                        ),
                    ),
                schedule = Schedule(context, WorkManager.getInstance(context), userJobs = { _, _ -> false }),
            )
    }

    @After
    fun clear() = notice.show(null)

    @Test
    fun theAccessNoticeIsClearedWhenThePhonesPhotosLeaveAndNotBefore() =
        runBlocking {
            notice.show(SourceError.PermissionRevoked)
            engine.phoneWatch.updateNow()
            assertEquals(1, shown(), "a library without the phone's photos leaves the notice alone")

            val phone = (engine.folders.addPhone() as AddFolderResult.Added).sourceId
            engine.phoneWatch.updateNow()
            notice.show(SourceError.PermissionRevoked)
            engine.folders.remove(phone, fromLibrary = true)
            engine.phoneWatch.updateNow()

            assertEquals(0, shown())
        }

    // Android posts and cancels a moment after the call returns.
    private fun shown(): Int {
        Thread.sleep(SETTLE_MS)
        return manager.activeNotifications.count { it.id == Notifications.PHONE_ACCESS }
    }

    private companion object {
        const val SETTLE_MS = 500L
    }
}
