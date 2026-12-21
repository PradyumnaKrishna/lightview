// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.smart.derived

import `in`.onpy.lightview.engine.PipelineHarness
import `in`.onpy.lightview.engine.models.Component
import `in`.onpy.lightview.engine.models.installFake
import `in`.onpy.lightview.engine.smart.analysis.Pass
import `in`.onpy.lightview.engine.smart.analysis.PeopleMode
import `in`.onpy.lightview.engine.smart.analysis.fakePlans
import kotlinx.coroutines.test.runTest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit.SECONDS
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertTrue

class DerivedLockTest {
    @Test
    fun `the store's writes wait for its lock, and a search's read doesn't`() =
        runTest {
            val h =
                PipelineHarness().apply {
                    indexed("a.jpg", "b.jpg")
                    Component.entries.forEach { models.installFake(fakePlans().packFor(it)) }
                }
            h.analysis().slice { true }
            val store = h.store
            val comparer = checkNotNull(store.activeComparer())
            val set = checkNotNull(store.images.activeSet())
            val pass = fakePlans().plan(Component.PhotoSearch, PeopleMode.Standard).passes.single() as Pass.Encode
            val held = CountDownLatch(1)
            val release = CountDownLatch(1)
            thread { store.locked { held.countDown().also { release.await() } } }
            held.await()

            val search = started { store.images.vectors(set) }
            val writes =
                listOf(
                    started { store.record(emptyList()) },
                    started { store.switchComparer(comparer) },
                    started { store.dropComparersBut(setOf(comparer)) },
                    started { store.images.switch(pass) },
                    started { store.faces() },
                    started { store.forget(listOf(h.contentKey("a.jpg"))) },
                )
            assertTrue(search.await(5, SECONDS))
            Thread.sleep(200)
            assertTrue(writes.none { it.count == 0L })
            release.countDown()

            assertTrue(writes.all { it.await(5, SECONDS) })
        }

    private fun started(call: () -> Unit) =
        CountDownLatch(1).also { done -> thread { call().also { done.countDown() } } }
}
