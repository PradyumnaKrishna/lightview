// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source

/**
 * What an expected failure means to the user, by what they can do about it: wait to be
 * online, sign in, grant access, free space, or nothing for this file. Judged once here,
 * so every host only translates it.
 */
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

            SourceError.Unknown -> Cause.Unknown
        }
