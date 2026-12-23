// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis

import `in`.onpy.lightview.engine.smart.people.FaceGroups
import `in`.onpy.lightview.engine.smart.people.Vote

/**
 * One comparer's cosine thresholds, measured on public faces. A new profile only regroups from stored
 * faces, with no analysis, unless it lowers [FaceQuality.Bars.poor]: faces under it were stored with no vector.
 *
 * @property lead by how much a person must beat the next to take a face by vote.
 * @property coverNorm from where this comparer tells about half of faces apart to where telling them
 *   apart levels off.
 */
data class FaceProfile(
    val bars: FaceQuality.Bars,
    val rules: FaceGroups.Rules,
    val vote: Vote,
    val lead: Float,
    val suggestFloor: Float,
    val sameFloor: Float,
    val coverNorm: ClosedFloatingPointRange<Float>,
) {
    companion object {
        /**
         * The default thresholds, measured on public portraits and made-up group photos. Bars: Good is
         * where faces are told apart ~90%+ of the time, Poor under ~70%; a yaw of 1 keeps profiles Fair.
         * Rules: no setting grouped two unrelated people across 49 test libraries; join decides how often
         * look-alike relatives share a group.
         */
        internal val DEFAULT =
            FaceProfile(
                bars =
                    FaceQuality.Bars(
                        good =
                            FaceQuality.Bar(
                                size = 40,
                                score = 0.80f,
                                sharpness = 40f,
                                yaw = 0.5f,
                                pitch = 0.3f,
                                norm = 29f,
                            ),
                        poor =
                            FaceQuality.Bar(
                                size = 24,
                                score = 0.72f,
                                sharpness = 10f,
                                yaw = 1f,
                                pitch = 0.45f,
                                norm = 26f,
                            ),
                    ),
                rules =
                    FaceGroups.Rules(
                        link = 0.54f,
                        shared = 4,
                        join = 0.49f,
                        width = 0.35f,
                        widthShare = 0.95f,
                        fairMargin = 0.05f,
                        fairLead = 0.05f,
                    ),
                vote = Vote(k = 5, min = 3, floor = 0.45f, fair = 0.05f),
                lead = 0.05f,
                suggestFloor = 0.40f,
                sameFloor = 0.45f,
                coverNorm = 25f..36f,
            )
    }
}
