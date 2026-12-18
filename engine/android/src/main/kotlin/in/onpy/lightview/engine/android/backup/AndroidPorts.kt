// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.engine.android.backup

import android.content.Context
import android.os.Build
import android.provider.Settings
import `in`.onpy.lightview.engine.android.notices.Milestones
import `in`.onpy.lightview.engine.android.notices.SyncNotifications
import `in`.onpy.lightview.engine.android.platform.AndroidBuild
import `in`.onpy.lightview.engine.android.platform.KeystoreSecrets
import `in`.onpy.lightview.engine.backup.BackupPorts
import `in`.onpy.lightview.engine.backup.sync.format.DeviceInfo

internal fun androidBackup(
    context: Context,
    secrets: KeystoreSecrets,
    milestones: Milestones,
    build: AndroidBuild,
): BackupPorts =
    BackupPorts(
        key = secrets.backupKey,
        passphrase = secrets.backupPassphrase,
        syncKey = secrets.syncKey,
        intents = secrets.intents,
        notices = SyncNotifications(context, milestones),
        device = {
            val model = Build.MODEL.orEmpty()
            val name = Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
            DeviceInfo(name?.takeIf { it.isNotBlank() } ?: model, model, build.versionName)
        },
    )
