// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.ml

/**
 * One comparer's cosine thresholds, measured on public faces. A new profile only regroups from stored
 * faces, with no analysis.
 *
 * @property lead by how much a person must beat the next to take a face by vote.
 * @property suggestFloor the likeness under which a group is not suggested for a person.
 * @property sameFloor the likeness under which another person is not suggested as the same one:
 *   a yes merges two people.
 */
data class FaceProfile(
    val bars: FaceQuality.Bars,
    val rules: FaceGroups.Rules,
    val vote: Vote,
    val lead: Float,
    val suggestFloor: Float,
    val sameFloor: Float,
)
