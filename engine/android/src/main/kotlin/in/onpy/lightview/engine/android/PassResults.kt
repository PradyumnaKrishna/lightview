// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import `in`.onpy.lightview.engine.io.StorageFull
import `in`.onpy.lightview.engine.metadata.ProcessReport
import `in`.onpy.lightview.engine.metadata.StopReason
import `in`.onpy.lightview.engine.preview.MasterReport
import `in`.onpy.lightview.engine.preview.ThumbnailReport
import `in`.onpy.lightview.engine.scan.ScanReport
import `in`.onpy.lightview.engine.scan.ScanStatus
import `in`.onpy.lightview.engine.source.SourceError
import java.time.Instant

/**
 * What a background pass leaves: more work for a follow-up, a source failure to retry
 * after, or a pause for local storage, which the next scheduled pass checks again.
 */
interface PassResult {
    val moreWork: Boolean
    val sourceFailed: Boolean

    /** Set when the pass paused because the phone's storage is low or full; never more work then. */
    val storageFull: StorageFull?

    /** What the run log records about a pass that ended well or left more work; null for nothing. */
    val note: String? get() = null
}

/** Outcome of one [LightViewEngine.indexAll] pass, per library folder. */
data class IndexResult(
    val scans: List<ScanReport>,
    val metadata: List<ProcessReport>,
    val thumbnails: List<ThumbnailReport>,
    /** Files gone from Drive for 30 days or more that the pass deleted from this phone (Maintenance.deleteLongGone). */
    val goneDeleted: Int = 0,
    /** Set when the pass paused for storage before it began, or a write outside the processors found the disk full. */
    private val paused: StorageFull? = null,
) : PassResult {
    override val storageFull: StorageFull?
        get() =
            paused
                ?: metadata.firstNotNullOfOrNull { (it.stop as? StopReason.LocalResource)?.cause }
                ?: thumbnails.firstNotNullOfOrNull { it.storageFull }

    override val moreWork: Boolean
        get() =
            storageFull == null &&
                (
                    scans.any { it.status == ScanStatus.Running && it.cause == null } ||
                        metadata.any { it.stop == StopReason.TimeUp } ||
                        thumbnails.any { !it.finished }
                )

    /** A folder could not be listed or read for a reason that may pass; see [mayPassOnItsOwn]. */
    override val sourceFailed: Boolean
        get() =
            scans.any { it.status == ScanStatus.Running && it.cause?.mayPassOnItsOwn == true } ||
                metadata.any { it.stop.isPassingSourceFailure }

    override val note: String?
        get() = if (goneDeleted > 0) "Deleted $goneDeleted files gone from Drive for 30 days" else null
}

/** Outcome of one [LightViewEngine.fetchMasters] pass, per library folder. */
data class PreviewPassResult(val reports: List<MasterReport>) : PassResult {
    override val storageFull: StorageFull?
        get() = reports.firstNotNullOfOrNull { (it.stop as? StopReason.LocalResource)?.cause }

    override val moreWork: Boolean get() = storageFull == null && reports.any { it.stop == StopReason.TimeUp }

    /** A folder's originals could not be read for a reason that may pass; see [mayPassOnItsOwn]. */
    override val sourceFailed: Boolean get() = reports.any { it.stop.isPassingSourceFailure }
}

/**
 * Whether a later attempt may succeed without the user: a dropped connection or a
 * server error may, while lost access or an expired sign-in waits for them (and is
 * shown as such), so retrying it would only spend battery.
 */
private val SourceError.mayPassOnItsOwn: Boolean
    get() = this != SourceError.PermissionRevoked && this != SourceError.AuthExpired

private val StopReason.isPassingSourceFailure: Boolean
    get() = this is StopReason.SourceUnavailable && error.mayPassOnItsOwn

/** [days] is null when no daily limit is set. */
data class PreviewEstimate(
    val scope: PreviewScope,
    val items: Long,
    val downloadBytes: Long,
    val storageBytes: Long,
    val days: Long?,
)

/** Which folders an index pass walks before reading metadata. */
sealed interface Walks {
    /**
     * Every folder not walked completely since [time]: the user asked to index then. A
     * restarted request keeps its time, so what it walked stays walked.
     */
    data class Since(val time: Instant) : Walks

    /** Folders whose last walk is old enough to repeat, and walks in progress: a scheduled pass. */
    data object Due : Walks

    /** None: only read metadata for files already listed. */
    data object None : Walks
}

enum class Start {
    Started,

    SignedOut,
}
