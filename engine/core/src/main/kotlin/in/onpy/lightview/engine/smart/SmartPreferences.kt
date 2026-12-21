// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart

import `in`.onpy.lightview.engine.smart.analysis.PeopleMode

/** Per device, never synced or backed up. */
data class SmartPreferences(
    val licencesAccepted: Set<String> = emptySet(),
    val peopleMode: PeopleMode = PeopleMode.Standard,
)
