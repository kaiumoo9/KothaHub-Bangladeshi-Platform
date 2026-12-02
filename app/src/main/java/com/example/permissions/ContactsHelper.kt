package com.example.permissions

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

/**
 * Safely reads device contacts for friend discovery when READ_CONTACTS is granted.
 */
class ContactsHelper(context: Context) {

    private val appContext = context.applicationContext

    fun hasContactsPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun getContactsJson(limit: Int = 200): String {
        if (!hasContactsPermission()) return "[]"
        val result = JSONArray()
        val seenPhones = HashSet<String>()

        runCatching {
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            appContext.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                val nameIndex =
                    cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val phoneIndex =
                    cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)

                while (cursor.moveToNext() && result.length() < limit) {
                    val name = if (nameIndex >= 0) cursor.getString(nameIndex)?.trim().orEmpty() else ""
                    val phone = if (phoneIndex >= 0) cursor.getString(phoneIndex)?.trim().orEmpty() else ""
                    if (phone.isNotBlank() && seenPhones.add(phone)) {
                        result.put(
                            JSONObject().apply {
                                put("name", name)
                                put("phone", phone)
                            }
                        )
                    }
                }
            }
        }
        return result.toString()
    }
}
