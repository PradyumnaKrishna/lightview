// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import `in`.onpy.lightview.engine.pipeline.DataKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse

@RunWith(AndroidJUnit4::class)
class SettingsStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun newStore() =
        PreferenceDataStoreFactory.create(
            scope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
            produceFile = { File(context.cacheDir, "settings-${System.nanoTime()}.preferences_pb") },
        )

    private fun onMobileFrom(value: String): Set<DataKind> =
        runBlocking {
            val store = newStore()
            store.edit { it[stringPreferencesKey("mobile_data")] = value }
            SettingsStore(store).current().onMobile
        }

    @Test
    fun theSingleMobileDataChoiceKeptBeforePerKindSwitchesIsReadAsThem() {
        assertEquals(emptySet(), onMobileFrom("Never"))
        assertEquals(DataKind.entries.toSet(), onMobileFrom("Everything"))
        assertEquals(DataKind.ON_MOBILE_BY_DEFAULT, onMobileFrom("OpenedOnly"))
    }

    @Test
    fun theRetiredSwitchForWorkWithTheAppClosedIsDroppedOnTheNextWrite() =
        runBlocking {
            val store = newStore()
            val retired = booleanPreferencesKey("work_in_foreground")
            store.edit { it[retired] = false }

            SettingsStore(store).update { it.copy(groupByDate = false) }

            assertFalse(retired in store.data.first())
        }
}
