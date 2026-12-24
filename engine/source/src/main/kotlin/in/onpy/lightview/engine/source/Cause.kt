// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source

import `in`.onpy.lightview.engine.common.diskFullIn
import java.io.IOException

/** Grouped by what the user can do about it. [NoSpace] is the phone's storage; a full Drive concerns only sync. */
enum class Cause { Offline, SignedOut, NoPermission, NoSpace, Unreadable, Unknown }

val SourceError.cause: Cause
    get() =
        when (this) {
            SourceError.Offline, SourceError.RateLimited -> Cause.Offline

            SourceError.AuthExpired -> Cause.SignedOut

            SourceError.PermissionRevoked -> Cause.NoPermission

            SourceError.NotFound, SourceError.Changed, SourceError.ReadFailed, SourceError.Corrupt,
            SourceError.KeyMismatch,
            -> Cause.Unreadable

            SourceError.Unknown, SourceError.Unavailable -> Cause.Unknown
        }

/** For a library folder's root: one Drive no longer finds was moved or unshared, which reconnecting mends too. */
val SourceError.folderCause: Cause get() = if (this == SourceError.NotFound) Cause.NoPermission else cause

/** A failure caused by a full disk is [Cause.NoSpace]; any other, [Cause.Unreadable]. */
fun IOException.ownerCause(): Cause = if (diskFullIn(this) != null) Cause.NoSpace else Cause.Unreadable
