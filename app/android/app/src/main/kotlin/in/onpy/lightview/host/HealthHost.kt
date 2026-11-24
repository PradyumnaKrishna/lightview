// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import `in`.onpy.lightview.engine.android.LightViewEngine
import `in`.onpy.lightview.engine.android.Start
import `in`.onpy.lightview.engine.library.Check
import `in`.onpy.lightview.engine.library.CheckAction
import `in`.onpy.lightview.engine.library.CheckFacts
import `in`.onpy.lightview.engine.library.CheckKind
import `in`.onpy.lightview.engine.library.Issue
import `in`.onpy.lightview.engine.library.IssueCause
import `in`.onpy.lightview.engine.library.IssueKind
import `in`.onpy.lightview.engine.library.ProblemGroup
import `in`.onpy.lightview.engine.library.Severity
import `in`.onpy.lightview.engine.library.StandbyBucket
import `in`.onpy.lightview.engine.pipeline.GoneDeletion
import `in`.onpy.lightview.engine.pipeline.RepairKind
import `in`.onpy.lightview.engine.pipeline.RepairOffer
import `in`.onpy.lightview.engine.pipeline.RepairTarget
import `in`.onpy.lightview.engine.source.Cause
import `in`.onpy.lightview.engine.source.cause
import `in`.onpy.lightview.engine.work.WorkAttempts
import `in`.onpy.lightview.host.health.CauseMessage
import `in`.onpy.lightview.host.health.CheckActionMessage
import `in`.onpy.lightview.host.health.CheckFactsMessage
import `in`.onpy.lightview.host.health.CheckKindMessage
import `in`.onpy.lightview.host.health.CheckMessage
import `in`.onpy.lightview.host.health.DeleteGoneMessage
import `in`.onpy.lightview.host.health.DeleteGoneOutcomeMessage
import `in`.onpy.lightview.host.health.DetailsFactsMessage
import `in`.onpy.lightview.host.health.FolderListingMessage
import `in`.onpy.lightview.host.health.GoneFileMessage
import `in`.onpy.lightview.host.health.GoneMessage
import `in`.onpy.lightview.host.health.GroupCountMessage
import `in`.onpy.lightview.host.health.HealthApi
import `in`.onpy.lightview.host.health.HealthReportMessage
import `in`.onpy.lightview.host.health.HeldSweepMessage
import `in`.onpy.lightview.host.health.LastRunFactsMessage
import `in`.onpy.lightview.host.health.ListingFactsMessage
import `in`.onpy.lightview.host.health.ProblemFailureMessage
import `in`.onpy.lightview.host.health.ProblemGroupMessage
import `in`.onpy.lightview.host.health.ProblemKindMessage
import `in`.onpy.lightview.host.health.ProblemMessage
import `in`.onpy.lightview.host.health.ProblemStageMessage
import `in`.onpy.lightview.host.health.RepairKindMessage
import `in`.onpy.lightview.host.health.RepairOfferMessage
import `in`.onpy.lightview.host.health.SeverityMessage
import `in`.onpy.lightview.host.health.StandbyBucketMessage
import `in`.onpy.lightview.host.health.StandbyFactsMessage
import `in`.onpy.lightview.host.health.StorageFactsMessage
import `in`.onpy.lightview.host.health.UnlistedMessage

/**
 * Library health and repairs over contract v2.
 *
 * @param show opens a system settings screen; false when the phone has none for it.
 */
internal class HealthHost(
    private val engine: () -> LightViewEngine,
    private val packageName: String,
    private val show: (Intent) -> Boolean,
) : HealthApi {
    override suspend fun report(): HealthReportMessage {
        val report = engine().health.report()
        return HealthReportMessage(
            checks = report.checks.map { it.toMessage() },
            heldSweeps = report.heldSweeps.map { HeldSweepMessage(it.folderId, it.name, it.missing) },
            unlisted = report.unlisted.map { UnlistedMessage(it.folderId, it.path, it.error.cause.toMessage()) },
            groups =
                report.groups.map { (group, count) ->
                    GroupCountMessage(group.toMessage(), count.files.toLong(), count.hidden.toLong())
                },
            goneFiles = report.gone.files.toLong(),
            goneHidden = report.gone.hidden.toLong(),
        )
    }

    override suspend fun gone(folderId: Long?): GoneMessage {
        val gone = engine().issues.gone(folderId)
        return GoneMessage(
            files = gone.files.map { GoneFileMessage(it.id, it.name, it.folder, it.size, it.since.toEpochMilli()) },
            hidden = gone.hidden.toLong(),
        )
    }

    override suspend fun deleteGone(ids: List<Long>): DeleteGoneMessage =
        when (val outcome = engine().deleteGone(ids.toSet())) {
            is GoneDeletion.Deleted -> DeleteGoneMessage(DeleteGoneOutcomeMessage.DELETED, outcome.files.toLong())
            GoneDeletion.WalkRunning -> DeleteGoneMessage(DeleteGoneOutcomeMessage.WALK_RUNNING, 0)
            GoneDeletion.SweepHeld -> DeleteGoneMessage(DeleteGoneOutcomeMessage.SWEEP_HELD, 0)
        }

    override suspend fun problems(group: ProblemGroupMessage): List<ProblemMessage> =
        engine().issues.list(group.toEngine()).map { it.toMessage() }

    override suspend fun retry(group: ProblemGroupMessage, ids: List<String>?): Long =
        (if (ids == null) engine().issues.retry(group.toEngine()) else engine().issues.retry(ids)).toLong()

    override suspend fun ignore(group: ProblemGroupMessage, ids: List<String>?, ignored: Boolean) {
        val issues = engine().issues
        when {
            ids == null -> issues.ignore(group.toEngine(), ignored)
            ignored -> issues.ignore(ids)
            else -> issues.unignore(ids)
        }
    }

    override suspend fun fixCheck(kind: CheckKindMessage, onMobileData: Boolean): CauseMessage? {
        val check = engine().health.checks().firstOrNull { it.kind == kind.toEngine() } ?: return null
        when (check.action) {
            // A phone without the screen says so, rather than the tap seeming to work.
            CheckAction.Allow -> {
                if (!show(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))) return CauseMessage.UNKNOWN
            }

            CheckAction.OpenSettings -> {
                val details =
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                if (!show(details)) return CauseMessage.UNKNOWN
            }

            CheckAction.IndexNow -> {
                return engine().indexNow(onMobileData).toMessage()
            }

            CheckAction.ReadNow -> {
                return engine().readDetailsNow(onMobileData).toMessage()
            }

            null -> {
                Unit
            }
        }
        return null
    }

    override suspend fun ignoreCheck(kind: CheckKindMessage, ignored: Boolean) =
        engine().ignoreCheck(kind.toEngine(), ignored)

    override suspend fun repairs(itemIds: List<String>?): List<RepairOfferMessage> =
        engine().maintenance.offers(target(itemIds)).map { it.toMessage() }

    override suspend fun repair(itemIds: List<String>?, ids: List<String>): Long =
        engine().repair(target(itemIds), RepairKind.named(ids.toSet())).toLong()

    private fun target(itemIds: List<String>?) = itemIds?.let { RepairTarget.Items(it.toSet()) } ?: RepairTarget.Library

    private fun Check.toMessage() =
        CheckMessage(
            kind = kind.toMessage(),
            severity =
                when (severity) {
                    Severity.Fine -> SeverityMessage.FINE
                    Severity.Handled -> SeverityMessage.HANDLED
                    Severity.NeedsYou -> SeverityMessage.NEEDS_YOU
                    Severity.CantFixHere -> SeverityMessage.CANT_FIX_HERE
                    Severity.Unknown -> SeverityMessage.UNKNOWN
                },
            ignored = ignored,
            facts = facts?.toMessage(),
            action =
                when (action) {
                    CheckAction.Allow -> CheckActionMessage.ALLOW
                    CheckAction.OpenSettings -> CheckActionMessage.OPEN_SETTINGS
                    CheckAction.IndexNow -> CheckActionMessage.INDEX_NOW
                    CheckAction.ReadNow -> CheckActionMessage.READ_NOW
                    null -> null
                },
        )

    private fun CheckFacts.toMessage(): CheckFactsMessage =
        when (this) {
            is CheckFacts.Listing -> {
                ListingFactsMessage(folders.map { FolderListingMessage(it.name, it.finishedAt?.toEpochMilli()) })
            }

            is CheckFacts.Details -> {
                DetailsFactsMessage(oldestWaiting?.toEpochMilli(), budgetSpent)
            }

            is CheckFacts.LastRun -> {
                LastRunFactsMessage(at?.toEpochMilli())
            }

            is CheckFacts.Standby -> {
                StandbyFactsMessage(
                    when (bucket) {
                        StandbyBucket.Active -> StandbyBucketMessage.ACTIVE
                        StandbyBucket.WorkingSet -> StandbyBucketMessage.WORKING_SET
                        StandbyBucket.Frequent -> StandbyBucketMessage.FREQUENT
                        StandbyBucket.Rare -> StandbyBucketMessage.RARE
                        StandbyBucket.Restricted -> StandbyBucketMessage.RESTRICTED
                        StandbyBucket.Other -> StandbyBucketMessage.OTHER
                    },
                )
            }

            is CheckFacts.Storage -> {
                StorageFactsMessage(freeBytes, floorBytes, paused)
            }
        }

    private fun Issue.toMessage() =
        ProblemMessage(
            id = assetId,
            name = name,
            folder = folder,
            bytes = size,
            kind =
                when (kind) {
                    IssueKind.Waiting -> ProblemKindMessage.WAITING
                    IssueKind.SetAside -> ProblemKindMessage.SET_ASIDE
                    IssueKind.Unreadable -> ProblemKindMessage.UNREADABLE
                    IssueKind.Undecodable -> ProblemKindMessage.UNDECODABLE
                },
            stage =
                when (stage) {
                    WorkAttempts.Stage.Metadata -> ProblemStageMessage.DETAILS
                    WorkAttempts.Stage.Master -> ProblemStageMessage.PREVIEW
                    WorkAttempts.Stage.Analysis -> ProblemStageMessage.ANALYSIS
                },
            failure =
                when (cause) {
                    IssueCause.NotFound -> ProblemFailureMessage.NOT_FOUND
                    IssueCause.Changed -> ProblemFailureMessage.CHANGED
                    IssueCause.ReadFailed -> ProblemFailureMessage.READ_FAILED
                    IssueCause.Interrupted -> ProblemFailureMessage.INTERRUPTED
                    IssueCause.Other -> ProblemFailureMessage.OTHER
                    null -> null
                },
            cause = ownerCause.toMessage(),
            detail = detail,
            attempts = attempts ?: 0,
            maxAttempts = maxAttempts.toLong(),
            lastTry = lastAttemptAt?.toEpochMilli(),
            nextTry = nextAttemptAt?.toEpochMilli(),
        )

    private fun RepairOffer.toMessage() =
        RepairOfferMessage(
            id = kind.id,
            kind =
                when (kind) {
                    RepairKind.Rederive -> RepairKindMessage.REDERIVE
                    RepairKind.PreviewAgain -> RepairKindMessage.PREVIEW_AGAIN
                    RepairKind.ExtraPreviews -> RepairKindMessage.EXTRA_PREVIEWS
                },
            label = kind.id,
            files = files.toLong(),
            recommended = recommended,
            downloadBytes = downloadBytes,
            freedBytes = freedBytes,
            comesBackBytes = comesBackBytes,
        )

    private fun ProblemGroup.toMessage() =
        when (this) {
            ProblemGroup.Waiting -> ProblemGroupMessage.WAITING
            ProblemGroup.SetAside -> ProblemGroupMessage.SET_ASIDE
            ProblemGroup.Unreadable -> ProblemGroupMessage.UNREADABLE
            ProblemGroup.NoPreview -> ProblemGroupMessage.NO_PREVIEW
            ProblemGroup.Ignored -> ProblemGroupMessage.IGNORED
        }

    private fun ProblemGroupMessage.toEngine() =
        when (this) {
            ProblemGroupMessage.WAITING -> ProblemGroup.Waiting
            ProblemGroupMessage.SET_ASIDE -> ProblemGroup.SetAside
            ProblemGroupMessage.UNREADABLE -> ProblemGroup.Unreadable
            ProblemGroupMessage.NO_PREVIEW -> ProblemGroup.NoPreview
            ProblemGroupMessage.IGNORED -> ProblemGroup.Ignored
        }

    private fun CheckKind.toMessage() =
        when (this) {
            CheckKind.Listing -> CheckKindMessage.LISTING
            CheckKind.Details -> CheckKindMessage.DETAILS
            CheckKind.LastRun -> CheckKindMessage.LAST_RUN
            CheckKind.BatteryExempt -> CheckKindMessage.BATTERY_EXEMPT
            CheckKind.StandbyBucket -> CheckKindMessage.STANDBY_BUCKET
            CheckKind.PowerSave -> CheckKindMessage.POWER_SAVE
            CheckKind.BackgroundRestricted -> CheckKindMessage.BACKGROUND_RESTRICTED
            CheckKind.SamsungSleeping -> CheckKindMessage.SAMSUNG_SLEEPING
            CheckKind.Storage -> CheckKindMessage.STORAGE
        }

    private fun CheckKindMessage.toEngine() =
        when (this) {
            CheckKindMessage.LISTING -> CheckKind.Listing
            CheckKindMessage.DETAILS -> CheckKind.Details
            CheckKindMessage.LAST_RUN -> CheckKind.LastRun
            CheckKindMessage.BATTERY_EXEMPT -> CheckKind.BatteryExempt
            CheckKindMessage.STANDBY_BUCKET -> CheckKind.StandbyBucket
            CheckKindMessage.POWER_SAVE -> CheckKind.PowerSave
            CheckKindMessage.BACKGROUND_RESTRICTED -> CheckKind.BackgroundRestricted
            CheckKindMessage.SAMSUNG_SLEEPING -> CheckKind.SamsungSleeping
            CheckKindMessage.STORAGE -> CheckKind.Storage
        }

    private fun Start.toMessage() =
        when (this) {
            Start.Started -> null
            Start.SignedOut -> CauseMessage.SIGNED_OUT
        }

    // A translation only: core judges causes (Cause), and Pigeon files can't share the enum.
    private fun Cause.toMessage() =
        when (this) {
            Cause.Offline -> CauseMessage.OFFLINE
            Cause.SignedOut -> CauseMessage.SIGNED_OUT
            Cause.NoPermission -> CauseMessage.NO_PERMISSION
            Cause.NoSpace -> CauseMessage.NO_SPACE
            Cause.Unreadable -> CauseMessage.UNREADABLE
            Cause.Unknown -> CauseMessage.UNKNOWN
        }
}
