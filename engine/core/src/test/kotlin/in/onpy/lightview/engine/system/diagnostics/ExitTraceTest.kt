// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.system.diagnostics
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExitTraceTest {
    private val dump =
        """
        ----- pid 4242 at 2026-12-12 13:00:00.000 -----
        Cmd line: in.onpy.lightview

        "main" prio=5 tid=1 Blocked
          | group="main" sCount=1 ucsCount=0 flags=1 obj=0x72a0 self=0xb400
          | sysTid=4242 nice=-10 cgrp=top-app sched=0/0 handle=0x7f00
          native: #00 pc 000000000009f3f8  /data/app/~~a1==/in.onpy.lightview-b2==/lib/arm64/libflutter.so (BuildId: 1f2e)
          at io.flutter.embedding.engine.FlutterJNI.nativeSurfaceCreated(Native method)
          - waiting to lock <0x0ab1> (a java.lang.Object) held by thread 23

        "1.raster" sysTid=4300
            #00 pc 0000000000051a2c  /vendor/lib64/hw/vulkan.adreno.so (BuildId: 9c8d)

        "OkHttp Dispatcher" prio=5 tid=23 Native
          at in.onpy.lightview.engine.Holder.hold(Holder.kt:12)

        "Binder:4242_2" prio=5 tid=12 Native
          at android.os.BinderProxy.transact(Native method)

        "pool-3-thread-1" prio=5 tid=31 Waiting
          at /storage/emulated/0/DCIM/Ana's birthday.jpg
        """.trimIndent()

    @Test
    fun `keeps the main thread, the lock it waits for and Flutter's threads, with file names only`() {
        val trace = ExitTrace.of(dump)!!

        assertTrue("FlutterJNI.nativeSurfaceCreated" in trace)
        assertTrue("libflutter.so (BuildId: 1f2e)" in trace)
        assertTrue("vulkan.adreno.so" in trace)
        assertTrue("Holder.hold" in trace)
        assertFalse("BinderProxy" in trace)
        assertFalse("Ana" in trace)
        assertFalse("/data/app" in trace)
        assertFalse("sysTid=4242" in trace)
    }

    @Test
    fun `a dump without a main thread gives nothing`() {
        assertNull(ExitTrace.of("\"1.raster\" sysTid=4300\n  #00 pc 0 libc.so\n"))
    }
}
