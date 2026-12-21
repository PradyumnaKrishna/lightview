// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.analysis

import `in`.onpy.lightview.engine.smart.people.FaceGroups
import `in`.onpy.lightview.engine.smart.people.Vote

/**
 * One comparer's cosine thresholds, measured on public faces. A new profile only regroups from stored
 * faces, with no analysis.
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
         * `w600k_mbf`'s thresholds, measured with `det_500m` on public portraits and made-up group
         * photos. Bars: Good is where faces are told apart 95% of the time, Poor under 60%; a yaw
         * of 1 keeps profiles Fair. Rules: no setting grouped two unrelated people; join decides
         * how often look-alike relatives share a group (twins in 10 of 49 test libraries at 0.50,
         * a middle way).
         */
        internal val MOBILEFACENET =
            FaceProfile(
                bars =
                    FaceQuality.Bars(
                        good =
                            FaceQuality.Bar(
                                size = 40,
                                score = 0.75f,
                                sharpness = 40f,
                                yaw = 0.5f,
                                pitch = 0.3f,
                                norm = 22f,
                            ),
                        poor =
                            FaceQuality.Bar(
                                size = 24,
                                score = 0.6f,
                                sharpness = 10f,
                                yaw = 1f,
                                pitch = 0.45f,
                                norm = 18f,
                            ),
                    ),
                rules =
                    FaceGroups.Rules(
                        link = 0.55f,
                        shared = 4,
                        join = 0.50f,
                        width = 0.35f,
                        widthShare = 0.95f,
                        fairMargin = 0.05f,
                        fairLead = 0.05f,
                    ),
                vote = Vote(k = 5, min = 3, floor = 0.45f, fair = 0.05f),
                lead = 0.05f,
                suggestFloor = 0.35f,
                sameFloor = 0.45f,
                coverNorm = 17f..25f,
            )

        /**
         * `w600k_r50`'s middle setting: its cosines run higher than MobileFaceNet's, so the norm
         * Good bar, link, join and the vote floor move up; its norms are lower, and telling faces
         * apart levels off from 21.
         */
        internal val ARCFACE_R50 =
            MOBILEFACENET.copy(
                bars = MOBILEFACENET.bars.copy(good = MOBILEFACENET.bars.good.copy(norm = 19f)),
                rules = MOBILEFACENET.rules.copy(link = 0.60f, join = 0.54f),
                vote = MOBILEFACENET.vote.copy(floor = 0.55f),
                coverNorm = 17f..21f,
            )
    }
}
