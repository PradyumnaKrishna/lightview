// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.source.crypt

sealed interface CryptProblem {
    data object EncryptedConfig : CryptProblem

    data object NoCryptRemote : CryptProblem

    data object NoPassword : CryptProblem

    data object UnknownNameMode : CryptProblem

    data class UnsupportedEncoding(val encoding: String) : CryptProblem
}
