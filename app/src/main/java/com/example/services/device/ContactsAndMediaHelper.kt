package com.example.services.device

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ContactMatch(
    val displayName: String,
    val phoneNumber: String,
    val normalizedDigits: String
)

data class GalleryPhotoMatch(
    val contentUri: String,
    val displayName: String,
    val folderName: String,
    val dateFormatted: String,
    val dateMillis: Long
)

/**
 * Native Android Contacts lookup via [ContactsContract.CommonDataKinds.Phone].
 */
object ContactsLookupHelper {

    fun isContactsPermissionGranted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context.applicationContext,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED

    fun searchContacts(context: Context, query: String, limit: Int = 8): List<ContactMatch> {
        if (!isContactsPermissionGranted(context)) return emptyList()
        val trimmed = query.trim()
        val results = mutableListOf<ContactMatch>()
        val seenKeys = HashSet<String>()

        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        val selection = if (trimmed.isNotBlank()) {
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ? OR ${ContactsContract.CommonDataKinds.Phone.NUMBER} LIKE ?"
        } else {
            null
        }
        val selectionArgs = if (trimmed.isNotBlank()) {
            arrayOf("%$trimmed%", "%$trimmed%")
        } else {
            null
        }

        try {
            context.applicationContext.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                val nameCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext() && results.size < limit) {
                    val name = if (nameCol >= 0) cursor.getString(nameCol)?.trim().orEmpty() else ""
                    val number = if (numCol >= 0) cursor.getString(numCol)?.trim().orEmpty() else ""
                    if (number.isBlank()) continue
                    val digits = number.replace(Regex("[^0-9+]"), "")
                    val dedupKey = "${name.lowercase()}|$digits"
                    if (seenKeys.add(dedupKey)) {
                        results.add(
                            ContactMatch(
                                displayName = name.ifBlank { number },
                                phoneNumber = number,
                                normalizedDigits = digits
                            )
                        )
                    }
                }
            }
        } catch (_: Exception) {
        }
        return results
    }
}

/**
 * Native Android Gallery & Photo search/share helper using [MediaStore.Images.Media].
 */
object MediaGalleryHelper {

    fun isPhotosPermissionGranted(context: Context): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(
            context.applicationContext,
            perm
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun searchPhotos(
        context: Context,
        query: String = "",
        limit: Int = 8
    ): List<GalleryPhotoMatch> {
        if (!isPhotosPermissionGranted(context)) return emptyList()
        val trimmed = query.trim().lowercase()
        val results = mutableListOf<GalleryPhotoMatch>()
        val formatter = SimpleDateFormat("MMM d, yyyy HH:mm", Locale.getDefault())

        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.DATE_ADDED
        )

        try {
            context.applicationContext.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                null,
                null,
                "${MediaStore.Images.Media.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndex(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndex(MediaStore.Images.Media.DISPLAY_NAME)
                val bucketCol = cursor.getColumnIndex(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                val takenCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_TAKEN)
                val addedCol = cursor.getColumnIndex(MediaStore.Images.Media.DATE_ADDED)

                var scanned = 0
                while (cursor.moveToNext() && results.size < limit && scanned < 250) {
                    scanned++
                    val id = if (idCol >= 0) cursor.getLong(idCol) else continue
                    val displayName = if (nameCol >= 0) cursor.getString(nameCol).orEmpty() else "IMG_$id"
                    val bucket = if (bucketCol >= 0) cursor.getString(bucketCol).orEmpty() else "Gallery"
                    val dateTaken = if (takenCol >= 0) cursor.getLong(takenCol) else 0L
                    val dateAdded = if (addedCol >= 0) cursor.getLong(addedCol) * 1000L else 0L
                    val ts = if (dateTaken > 0L) dateTaken else dateAdded
                    val formattedDate = if (ts > 0L) formatter.format(Date(ts)) else "Recent"

                    val matchesFilter = trimmed.isBlank() ||
                        trimmed in setOf("latest", "recent", "last", "newest", "photo", "image", "picture") ||
                        displayName.lowercase().contains(trimmed) ||
                        bucket.lowercase().contains(trimmed) ||
                        formattedDate.lowercase().contains(trimmed)

                    if (matchesFilter) {
                        val contentUri = ContentUris.withAppendedId(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            id
                        )
                        results.add(
                            GalleryPhotoMatch(
                                contentUri = contentUri.toString(),
                                displayName = displayName,
                                folderName = bucket.ifBlank { "Gallery" },
                                dateFormatted = formattedDate,
                                dateMillis = ts
                            )
                        )
                    }
                }
            }
        } catch (_: Exception) {
        }
        return results
    }

    fun openPhotoInGallery(context: Context, uriString: String): Boolean {
        return try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse(uriString), "image/*")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.applicationContext.startActivity(intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun sharePhotoToApp(
        context: Context,
        uriString: String,
        targetAppName: String = "whatsapp",
        caption: String = ""
    ): Pair<Boolean, String> {
        val appCtx = context.applicationContext
        val uri = try {
            Uri.parse(uriString)
        } catch (_: Exception) {
            return false to "Invalid photo URI."
        }
        val targetPkg = when (targetAppName.trim().lowercase()) {
            "whatsapp", "wa" -> when {
                appCtx.packageManager.getLaunchIntentForPackage("com.whatsapp") != null -> "com.whatsapp"
                appCtx.packageManager.getLaunchIntentForPackage("com.whatsapp.w4b") != null -> "com.whatsapp.w4b"
                else -> null
            }
            "instagram", "ig" -> "com.instagram.android"
            "telegram" -> "org.telegram.messenger"
            "gmail", "email" -> "com.google.android.gm"
            else -> null
        }

        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            if (caption.isNotBlank()) {
                putExtra(Intent.EXTRA_TEXT, caption)
            }
            if (!targetPkg.isNullOrBlank()) {
                setPackage(targetPkg)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }

        return try {
            if (shareIntent.resolveActivity(appCtx.packageManager) != null) {
                appCtx.startActivity(shareIntent)
                true to "Shared photo to ${targetAppName.ifBlank { "the selected app" }}."
            } else {
                // Fallback to Android system chooser
                val chooser = Intent.createChooser(
                    Intent(Intent.ACTION_SEND).apply {
                        type = "image/*"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        if (caption.isNotBlank()) putExtra(Intent.EXTRA_TEXT, caption)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    },
                    "Share Photo"
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appCtx.startActivity(chooser)
                true to "Opened share sheet with your photo."
            }
        } catch (e: Exception) {
            false to (e.localizedMessage ?: "Unable to share photo.")
        }
    }
}
