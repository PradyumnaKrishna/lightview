// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.crypt
import `in`.onpy.lightview.engine.source.SourceError

sealed interface CryptProblem {
    data object EncryptedConfig : CryptProblem

    data class NoSuchRemote(val remote: String) : CryptProblem

    data object NoCryptRemote : CryptProblem

    data object SeveralRemotes : CryptProblem

    data object NoPassword : CryptProblem

    data object UnknownNameMode : CryptProblem

    data class UnsupportedEncoding(val encoding: String) : CryptProblem

    data class CantCheck(val folder: String, val error: SourceError) : CryptProblem

    data class DoesNotOpen(val folder: String) : CryptProblem

    data object DoesNotOpenLibrary : CryptProblem
}
