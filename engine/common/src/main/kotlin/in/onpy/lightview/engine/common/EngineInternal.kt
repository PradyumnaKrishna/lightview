// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.common

/**
 * Public only so another of the engine's JVM modules can reach it. Only those modules opt in: the Android
 * engine, the runtimes and the hosts never do, so a host can't skip what the engine checks before it.
 */
@RequiresOptIn(level = RequiresOptIn.Level.ERROR, message = "For the engine's own modules only")
@Retention(AnnotationRetention.BINARY)
@Target(
    AnnotationTarget.CLASS,
    AnnotationTarget.CONSTRUCTOR,
    AnnotationTarget.FUNCTION,
    AnnotationTarget.PROPERTY,
)
annotation class EngineInternal
