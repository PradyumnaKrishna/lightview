// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source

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
