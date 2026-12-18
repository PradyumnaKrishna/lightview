// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source

import `in`.onpy.lightview.engine.data.choices.folderKey
import kotlin.test.Test
import kotlin.test.assertEquals

class FolderKindTest {
    @Test
    fun `the stored kinds keep their strings, and both Drive kinds share a folder key`() {
        assertEquals(listOf("drive", "drive-crypt", "phone"), FolderKind.entries.map { it.dbValue })
        assertEquals("drive:root", folderKey(FolderKind.DriveCrypt.dbValue, "root"))
    }
}
