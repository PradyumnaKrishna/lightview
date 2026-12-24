// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.notices

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.android.media.OwnerDownloads
import `in`.onpy.lightview.engine.android.media.ending
import `in`.onpy.lightview.engine.android.work.ModelNotice
import `in`.onpy.lightview.engine.android.work.WorkNotification
import `in`.onpy.lightview.engine.backup.sync.SyncProblem
import `in`.onpy.lightview.engine.backup.sync.state.IntentKind
import `in`.onpy.lightview.engine.backup.sync.state.IntentState
import `in`.onpy.lightview.engine.backup.sync.state.Milestone
import `in`.onpy.lightview.engine.browse.ExportRun
import `in`.onpy.lightview.engine.browse.ItemExport
import `in`.onpy.lightview.engine.browse.OriginalResult
import `in`.onpy.lightview.engine.library.connections.AccessAlert
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.source.SourceError
import `in`.onpy.lightview.engine.work.PipelineStatus
import `in`.onpy.lightview.engine.work.StageId
import `in`.onpy.lightview.engine.work.StageState
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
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
import kotlin.test.assertNull

/** Every notice's English, written out: moving the wording must leave each one as it is. */
@RunWith(AndroidJUnit4::class)
class NoticeWordingTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val now = Instant.parse("2026-12-17T12:00:00Z")
    private val access = AccessAlerts(context, Clock.fixed(now, ZoneOffset.UTC))
    private val milestones = Milestones(context)
    private val sync = SyncNotifications(context, milestones)
    private val phone = PhoneAccessNotice(context)
    private val syncPosted = context.getSharedPreferences("sync_notifications", Context.MODE_PRIVATE)

    private data class Words(val title: String?, val text: String? = null, val actions: List<String> = emptyList())

    @Before
    fun allowNotifications() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            InstrumentationRegistry
                .getInstrumentation()
                .uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        assumeTrue(context.getSystemService(NotificationManager::class.java).areNotificationsEnabled())
        clear()
    }

    @After
    fun clear() {
        access.show(null)
        sync.problem(null)
        phone.show(null)
        manager.cancelAll()
    }

    // Android posts a moment after the call returns.
    private fun posted(id: Int): Words? {
        Thread.sleep(SETTLE_MS)
        return manager.activeNotifications
            .firstOrNull { it.id == id }
            ?.notification
            ?.let(::words)
    }

    private fun words(notification: Notification) =
        Words(
            notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            notification.actions.orEmpty().map { it.title.toString() },
        )

    @Test
    fun accessAlerts() {
        fun shown(alert: AccessAlert): Words? {
            access.show(alert)
            return posted(Notifications.ACCESS_ALERT)
        }

        assertEquals(
            Words("Sign in to Google Drive", "New photos and backups wait until you do.", listOf("Sign in")),
            shown(AccessAlert.SignedOut(emptyList())),
        )
        assertEquals(
            Words(
                "Sign in to Google Drive",
                "New photos from a@example.com and b@example.com wait until you do.",
                listOf("Sign in"),
            ),
            shown(AccessAlert.SignedOut(listOf("a@example.com", "b@example.com"))),
        )
        assertEquals(
            Words("Can't open “Trips” in Drive", "Reconnect it to keep it up to date.", listOf("Reconnect")),
            shown(AccessAlert.AccessLost(listOf("Trips"))),
        )
        assertEquals(
            Words(
                "Can't open “Trips” and “Family” in Drive",
                "Reconnect them to keep them up to date.",
                listOf("Reconnect"),
            ),
            shown(AccessAlert.AccessLost(listOf("Trips", "Family"))),
        )
        assertEquals(
            Words("“Trips” hasn't updated in 5 days", "Open Light View to see why."),
            shown(AccessAlert.NotChecked("Trips", now - Duration.ofDays(5))),
        )
        assertEquals(
            Words("“Family” hasn't updated yet", "Open Light View to see why."),
            shown(AccessAlert.NotChecked("Family", null)),
        )
    }

    @Test
    fun syncProblems() {
        fun shown(problem: SyncProblem): Words? {
            sync.problem(null)
            sync.problem(problem)
            return posted(Notifications.SYNC_PROBLEM)
        }
        val startAgain = "Collections here stay. Turn Sync collections off and on to start again."

        assertEquals(
            Words("Sync was restarted on another device", "Turn Sync collections off and on here."),
            shown(SyncProblem.KeyChanged),
        )
        assertEquals(
            Words("Some sync data couldn't be read", "1 damaged file was skipped."),
            shown(SyncProblem.Damaged(1)),
        )
        assertEquals(
            Words("Some sync data couldn't be read", "3 damaged files were skipped."),
            shown(SyncProblem.Damaged(3)),
        )
        assertEquals(
            Words("Google Drive is full", "Free up space to keep syncing and backing up."),
            shown(SyncProblem.DriveFull),
        )
        assertEquals(
            Words("Update Light View on Pixel 9", "Sync waits until it is updated."),
            shown(SyncProblem.NeedsUpdate("Pixel 9")),
        )
        assertEquals(
            Words(
                "Pixel 9's collections went back to an older state",
                "Nothing was undone here; newer changes from that device may be missing.",
            ),
            shown(SyncProblem.Rollback("Pixel 9")),
        )
        assertEquals(
            Words("Sync data in Drive was deleted from Pixel 9", startAgain),
            shown(SyncProblem.LibraryDeleted("Pixel 9")),
        )
        assertEquals(
            Words("Light View's data in Drive was deleted", startAgain),
            shown(SyncProblem.LibraryDeleted(null)),
        )
        assertEquals(
            Words("Sync can't reach Drive", "Turn Sync collections off and on to allow it."),
            shown(SyncProblem.Unreachable(SourceError.PermissionRevoked)),
        )
    }

    @Test
    fun aSyncProblemPostedUnderItsOldTitleIsntPostedAgain() {
        syncPosted.edit().putString("posted", "Google Drive is full").commit()

        sync.problem(SyncProblem.DriveFull)
        assertNull(posted(Notifications.SYNC_PROBLEM))
        assertEquals("driveFull", syncPosted.getString("posted", null))

        sync.problem(SyncProblem.KeyChanged)
        assertEquals("Sync was restarted on another device", posted(Notifications.SYNC_PROBLEM)?.title)
    }

    @Test
    fun aSyncProblemIsPostedOnceByItsKey() {
        syncPosted.edit().putString("posted", "driveFull").commit()

        sync.problem(SyncProblem.DriveFull)
        assertNull(posted(Notifications.SYNC_PROBLEM))

        sync.problem(SyncProblem.KeyChanged)
        assertEquals("Sync was restarted on another device", posted(Notifications.SYNC_PROBLEM)?.title)
    }

    @Test
    fun milestones() {
        val reached = Milestone.entries.associateWith { Notifications.FIRST_MILESTONE + 4 + it.ordinal }
        reached.keys.forEach(milestones::reached)
        assertEquals(
            mapOf(
                Milestone.CollectionsReady to Words("Collections are ready on this phone"),
                Milestone.ContentsRestored to Words("Details and previews restored from your backup"),
                Milestone.BackedUp to Words("Details and previews are backed up"),
            ),
            reached.mapValues { posted(it.value) },
        )

        milestones.deletedFromDrive()
        assertEquals(Words("Light View data deleted from Drive"), posted(Notifications.FIRST_MILESTONE + 1))

        milestones.exported("/storage/Download/light-view.lvbackup", Uri.parse("content://test/backup"), 0)
        assertEquals(
            Words("Backup exported", "In /storage/Download · 0 B", listOf("Share")),
            posted(Notifications.FIRST_MILESTONE + 2),
        )

        milestones.restoredFromFile()
        assertEquals(Words("Restored from a file"), posted(Notifications.FIRST_MILESTONE + 3))
    }

    @Test
    fun phoneAccess() {
        phone.show(SourceError.PermissionRevoked)
        assertEquals(
            Words(
                "Light View can't see this phone's photos",
                "Allow access to show them and add new ones.",
                listOf("Allow"),
            ),
            posted(Notifications.PHONE_ACCESS),
        )
    }

    @Test
    fun ownerDownloads() {
        val downloads = OwnerDownloads(context)

        fun running(kind: OwnerDownloads.Kind, files: Int, videos: Boolean = false): Words? =
            runBlocking {
                downloads.run(
                    kind,
                    files,
                    totalBytes = 0,
                    stopped = { null },
                    ending = { null },
                    videos,
                ) { posted(it.id) }
            }
        val progress = "0 B of 0 B"

        assertEquals(Words("Opening the original", progress, listOf("Stop")), running(OwnerDownloads.Kind.View, 1))
        assertEquals(Words("Sharing the photo", progress, listOf("Stop")), running(OwnerDownloads.Kind.Share, 1))
        assertEquals(Words("Sharing 3 photos", progress, listOf("Stop")), running(OwnerDownloads.Kind.Share, 3))
        assertEquals(Words("Saving the photo", progress, listOf("Stop")), running(OwnerDownloads.Kind.Save, 1))
        assertEquals(Words("Saving 3 photos", progress, listOf("Stop")), running(OwnerDownloads.Kind.Save, 3))
        assertEquals(Words("Sharing the video", progress, listOf("Stop")), running(OwnerDownloads.Kind.Share, 1, true))
        assertEquals(Words("Sharing 3 videos", progress, listOf("Stop")), running(OwnerDownloads.Kind.Share, 3, true))
        assertEquals(Words("Saving the video", progress, listOf("Stop")), running(OwnerDownloads.Kind.Save, 1, true))
        assertEquals(Words("Saving 3 videos", progress, listOf("Stop")), running(OwnerDownloads.Kind.Save, 3, true))

        var id = 0
        runBlocking {
            downloads.run(OwnerDownloads.Kind.Save, 3, totalBytes = 0, stopped = { }, ending = { null }) {
                id = it.id
                downloads.stop(it.id)
                awaitCancellation()
            }
        }
        assertEquals(Words("Stopped"), posted(id))
    }

    @Test
    fun ownerReadsEndings() {
        val done = ItemExport.Done("/saved")
        val gone = ItemExport.Gone

        fun ending(results: List<ItemExport>, saved: Boolean, videos: Boolean = false) =
            ExportRun(results).ending(context, results.size, saved, videos)?.title

        assertEquals("Original ready", OriginalResult.Ready("/original", 1, 1).ending(context).title)
        assertEquals("Couldn't open the original", OriginalResult.Gone.ending(context).title)
        assertEquals("Saved to Downloads/Light View", ending(listOf(done), saved = true))
        assertEquals("Saved 3 photos to Downloads/Light View", ending(List(3) { done }, saved = true))
        assertEquals("Couldn't save the photo", ending(listOf(gone), saved = true))
        assertEquals("Couldn't share the photo", ending(listOf(gone), saved = false))
        assertEquals("Couldn't save 3 photos", ending(List(3) { gone }, saved = true))
        assertEquals("Couldn't share 3 photos", ending(List(3) { gone }, saved = false))
        assertEquals("Saved 1 of 3 photos", ending(listOf(done, gone, gone), saved = true))
        assertEquals("Shared 1 of 3 photos", ending(listOf(done, gone, gone), saved = false))
        assertEquals("Saved to Downloads/Light View", ending(listOf(done), saved = true, videos = true))
        assertEquals("Saved 3 videos to Downloads/Light View", ending(List(3) { done }, saved = true, videos = true))
        assertEquals("Couldn't save the video", ending(listOf(gone), saved = true, videos = true))
        assertEquals("Couldn't share the video", ending(listOf(gone), saved = false, videos = true))
        assertEquals("Couldn't save 3 videos", ending(List(3) { gone }, saved = true, videos = true))
        assertEquals("Couldn't share 3 videos", ending(List(3) { gone }, saved = false, videos = true))
        assertEquals("Saved 1 of 3 videos", ending(listOf(done, gone, gone), saved = true, videos = true))
        assertEquals("Shared 1 of 3 videos", ending(listOf(done, gone, gone), saved = false, videos = true))
    }

    @Test
    fun workNotification() {
        val notice = WorkNotification(context)

        fun shown(running: StageId?, deleting: IntentState? = null, left: Int? = 1234): Words {
            val stages = listOfNotNull(running?.let { StageState(it, left, waiting = null) })
            return words(notice.notification(PipelineStatus(running, stages), deleting))
        }
        val pause = listOf("Pause")

        try {
            assertEquals(
                mapOf(
                    StageId.Keys to "Checking the library's keys",
                    StageId.Choices to "Syncing collections",
                    StageId.Copy to "Syncing collections",
                    StageId.Walk to "Checking your folders",
                    StageId.FetchDetails to "Getting details from your backup",
                    StageId.FetchPreviews to "Getting previews from your backup",
                    StageId.Details to "Reading details",
                    StageId.Derive to "Making thumbnails",
                    StageId.Previews to "Downloading previews",
                    StageId.Upload to "Backing up details and previews",
                    StageId.Tidy to "Tidying up",
                ).mapValues { Words(it.value, "1,234 left", pause) },
                StageId.entries.filter { it != StageId.Analysis }.associateWith { shown(it) },
            )
            assertEquals(Words("Updating your library", null, pause), shown(StageId.Analysis))
            assertEquals(Words("Updating your library", null, pause), shown(null))
            assertEquals(
                Words("Deleting Light View data in Drive", "3 left", pause),
                shown(
                    StageId.Keys,
                    IntentState(1, IntentKind.DeleteAll, null, null, failed = false, left = 3),
                    left = null,
                ),
            )
            assertEquals(
                Words("Making thumbnails", null, pause),
                words(
                    notice.notification(
                        PipelineStatus(StageId.Derive, listOf(StageState(StageId.Derive, left = 0, waiting = null))),
                        null,
                    ),
                ),
            )
        } finally {
            notice.dismiss()
        }
    }

    @Test
    fun workNotificationHidesRoutineLocalWork() {
        val notice = WorkNotification(context)

        fun status(stage: StageId, left: Int?) = PipelineStatus(stage, listOf(StageState(stage, left, waiting = null)))

        try {
            notice.show(status(StageId.Derive, left = 0))
            assertNull(posted(Notifications.WORK))

            notice.show(status(StageId.Tidy, left = null))
            assertNull(posted(Notifications.WORK))

            notice.show(status(StageId.Derive, left = 3))
            assertEquals(Words("Making thumbnails", "3 left", listOf("Pause")), posted(Notifications.WORK))

            notice.show(status(StageId.Derive, left = 0))
            assertNull(posted(Notifications.WORK))
        } finally {
            notice.dismiss()
        }
    }

    @Test
    fun modelDownloads() {
        val notice = ModelNotice(context)

        fun shown(want: Component?) = words(notice.build(notice.title(want), percent = 42))

        val stop = listOf("Stop")
        assertEquals(Words("Downloading People", "42%", stop), shown(Component.People))
        assertEquals(Words("Downloading Photo search", "42%", stop), shown(Component.PhotoSearch))
        assertEquals(Words("Downloading", null, stop), words(notice.build(notice.title(null))))
    }

    @Test
    fun channels() {
        val expected =
            mapOf(
                Notifications.WORK_CHANNEL to "Library updates",
                Notifications.PROBLEMS_CHANNEL to "Needs your attention",
                Notifications.TRANSFERS_CHANNEL to "Transfers you start",
                Notifications.DONE_CHANNEL to "Finished",
            )
        Notifications.createChannels(context)
        assertEquals(expected, expected.keys.associateWith { manager.getNotificationChannel(it).name.toString() })
    }

    private companion object {
        const val SETTLE_MS = 500L
    }
}
