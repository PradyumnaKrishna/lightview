// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.pipeline

/**
 * @property always kinds needed whatever is pending: Check lists folders no walk is due for, and
 *   reads details of files not listed yet.
 */
enum class NowAction(val always: Set<MobileData>, val stages: Set<StageId>) {
    Check(setOf(MobileData.Indexing), setOf(StageId.Walk, StageId.FetchDetails, StageId.Details)),

    ReadDetails(emptySet(), setOf(StageId.FetchDetails, StageId.Details)),

    DownloadPreviews(emptySet(), setOf(StageId.FetchPreviews, StageId.Previews)),

    Sync(emptySet(), setOf(StageId.FetchDetails, StageId.FetchPreviews, StageId.Upload)),
    ;

    val kinds: Set<MobileData> get() = always + stages.mapNotNull { it.mobile }

    /** None unless [metered]: on Wi-Fi no yes is needed, and offline the work just waits. */
    suspend fun consentNeeded(
        metered: Boolean,
        onMobile: Set<MobileData>,
        hasWork: suspend (StageId) -> Boolean,
    ): Set<MobileData> {
        if (!metered) return emptySet()
        val pending = stages.filter { hasWork(it) }.mapNotNullTo(mutableSetOf()) { it.mobile }
        return always + pending - onMobile
    }
}
