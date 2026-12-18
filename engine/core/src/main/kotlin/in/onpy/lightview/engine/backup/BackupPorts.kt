// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.backup

import `in`.onpy.lightview.engine.backup.sync.DeviceInfoSource
import `in`.onpy.lightview.engine.backup.sync.SyncNotices
import `in`.onpy.lightview.engine.backup.sync.state.IntentSecrets
import `in`.onpy.lightview.engine.common.SecretStore
import `in`.onpy.lightview.engine.common.UnlockedSecretStore

/** Keys and passwords are sealed by the platform. */
class BackupPorts(
    val key: SecretStore,
    val passphrase: UnlockedSecretStore,
    val syncKey: SecretStore,
    val intents: IntentSecrets,
    val notices: SyncNotices,
    val device: DeviceInfoSource,
)
