// SPDX-License-Identifier: GPL-3.0-or-later
package `in`.onpy.lightview.host

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.DisplayNameSources
import `in`.onpy.lightview.host.people.ContactsAccessMessage
import `in`.onpy.lightview.host.people.ContactsApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Only names are read, per search; nothing about them is kept, logged or sent anywhere. */
internal class ContactsHost(
    private val activity: Activity,
    private val requests: ActivityRequests,
    private val showAppSettings: () -> Boolean,
) : ContactsApi {
    private val prefs get() = activity.getPreferences(Context.MODE_PRIVATE)

    private val granted get() = activity.checkSelfPermission(READ) == PackageManager.PERMISSION_GRANTED

    /**
     * Android's dialog explains itself only after a refusal and stops showing after a second
     * one, without saying so; dismissing it refuses nothing. So once Android has explained, no
     * longer explaining means it won't ask again. Called before and after each ask, it sees both.
     */
    override fun contactsAccess(): ContactsAccessMessage {
        val explains = activity.shouldShowRequestPermissionRationale(READ)
        return when {
            granted -> {
                // Taken back later, the permission can be asked for again.
                if (prefs.contains(EXPLAINED)) prefs.edit().remove(EXPLAINED).apply()
                ContactsAccessMessage.ALLOWED
            }

            explains -> {
                if (!prefs.contains(EXPLAINED)) prefs.edit().putBoolean(EXPLAINED, true).apply()
                ContactsAccessMessage.ASK
            }

            prefs.contains(EXPLAINED) -> {
                ContactsAccessMessage.SETTINGS
            }

            else -> {
                ContactsAccessMessage.ASK
            }
        }
    }

    override suspend fun askForContacts(): ContactsAccessMessage {
        when (contactsAccess()) {
            ContactsAccessMessage.ALLOWED -> Unit
            ContactsAccessMessage.SETTINGS -> showAppSettings()
            ContactsAccessMessage.ASK -> requests.permission(READ)
        }
        return contactsAccess()
    }

    override suspend fun contactNames(query: String, limit: Long): List<String> {
        if (query.isBlank() || limit <= 0 || !granted) return emptyList()
        val escaped =
            query
                .trim()
                .replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_")
        // Contacts sharing a name, in any case, come back once each; a few more rows still fill the limit.
        val uri =
            Contacts.CONTENT_URI
                .buildUpon()
                .appendQueryParameter(ContactsContract.LIMIT_PARAM_KEY, (limit * 4).toString())
                .build()
        return withContext(Dispatchers.IO) {
            activity.contentResolver
                .query(
                    uri,
                    arrayOf(NAME),
                    // Without a name of their own, Android names a contact by its number, email or company.
                    "$NAME LIKE ? ESCAPE '\\' AND ${Contacts.DISPLAY_NAME_SOURCE} >= ${DisplayNameSources.NICKNAME} " +
                        "AND ${Contacts.IN_VISIBLE_GROUP} = 1",
                    arrayOf("%$escaped%"),
                    "$NAME COLLATE LOCALIZED ASC",
                )?.use { rows ->
                    val names = LinkedHashMap<String, String>()
                    while (names.size < limit && rows.moveToNext()) {
                        val name = rows.getString(0)?.trim()
                        if (!name.isNullOrEmpty() && name.length <= MAX_NAME) names.putIfAbsent(name.lowercase(), name)
                    }
                    names.values.toList()
                }.orEmpty()
        }
    }

    private companion object {
        const val READ = Manifest.permission.READ_CONTACTS
        const val NAME = Contacts.DISPLAY_NAME_PRIMARY

        // Longer can't be a person's name.
        const val MAX_NAME = 100
        const val EXPLAINED = "contacts_explained"
    }
}
