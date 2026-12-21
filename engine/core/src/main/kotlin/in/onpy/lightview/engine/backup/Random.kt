// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup

import java.security.SecureRandom

internal fun randomBytes(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }
