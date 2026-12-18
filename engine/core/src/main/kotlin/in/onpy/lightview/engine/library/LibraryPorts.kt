// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.library

import `in`.onpy.lightview.engine.common.SecretStore
import `in`.onpy.lightview.engine.library.connections.AccessNotices
import `in`.onpy.lightview.engine.library.connections.Auth
import `in`.onpy.lightview.engine.library.previews.PreviewCodec
import `in`.onpy.lightview.engine.source.PhoneMedia

/** @property cryptConfig where rclone crypt configs are kept, sealed by the platform. */
class LibraryPorts(
    val auth: Auth,
    val cryptConfig: SecretStore,
    val phoneMedia: PhoneMedia,
    val previewCodec: PreviewCodec,
    val access: AccessNotices,
)
