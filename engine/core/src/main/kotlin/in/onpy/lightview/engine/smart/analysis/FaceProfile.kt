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
)
