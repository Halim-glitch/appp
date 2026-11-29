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

sealed interface ContactResolutionOutcome {
    data class Unique(val contact: ContactMatch) : ContactResolutionOutcome
    data class Ambiguous(val matches: List<ContactMatch>, val message: String) : ContactResolutionOutcome
    data class NotFound(val message: String) : ContactResolutionOutcome
    data class PermissionRequired(val message: String) : ContactResolutionOutcome
    data class InvalidQuery(val message: String) : ContactResolutionOutcome
}

data class GalleryPhotoMatch(
    val contentUri: String,
    val displayName: String,
    val folderName: String,
    val dateFormatted: String,
    val dateMillis: Long
)

/**
 * Privacy-scoped native Android Contacts lookup via [ContactsContract.CommonDataKinds.Phone].
 *
 * Safeguards:
 * - Refuses blank queries so the full contact list is never exposed to the AI.
 * - Returns only minimal fields (display name and phone number), capped to 5 results.
 * - Detects duplicate/ambiguous contact names instead of silently guessing.
 * - Never uploads contacts to any remote backend.
 */
object ContactsLookupHelper {

    fun isContactsPermissionGranted(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context.applicationContext,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED

    /**
     * Pure-Kotlin deterministic resolver for contact disambiguation.
     * Prefers an exact unique match; returns [ContactResolutionOutcome.Ambiguous] when multiple
     * distinct contacts or numbers match the user's query.
     */
    fun resolveFromCandidates(
        query: String,
        candidates: List<ContactMatch>
    ): ContactResolutionOutcome {
        val cleaned = query.trim()
        if (cleaned.length < 2) {
            return ContactResolutionOutcome.InvalidQuery(
                "Please provide at least 2 characters of the contact name or phone number."
            )
        }
        if (candidates.isEmpty()) {
            return ContactResolutionOutcome.NotFound("No saved contact matched '$cleaned'.")
        }

        // Deduplicate by normalized digits + lowercase name
        val deduped = candidates.distinctBy {
            "${it.displayName.trim().lowercase(Locale.US)}|${it.normalizedDigits}"
        }
        if (deduped.size == 1) {
            return ContactResolutionOutcome.Unique(deduped.first())
        }

        // Check if there is a single exact displayName match
        val exactNameMatches = deduped.filter {
            it.displayName.trim().equals(cleaned, ignoreCase = true)
        }
        if (exactNameMatches.size == 1) {
            return ContactResolutionOutcome.Unique(exactNameMatches.first())
        }

        // Check if all matches point to the exact same normalized phone number
        val distinctNumbers = deduped.map { it.normalizedDigits }.distinct()
        if (distinctNumbers.size == 1) {
            return ContactResolutionOutcome.Unique(deduped.first())
        }

        val pool = if (exactNameMatches.size > 1) exactNameMatches else deduped
        val limited = pool.take(5)
        val preview = limited.joinToString("; ") { "${it.displayName} (${it.phoneNumber})" }
        return ContactResolutionOutcome.Ambiguous(
            matches = limited,
            message = "Multiple contacts matched '$cleaned': $preview. Please specify which contact or number you mean."
        )
    }

    fun resolveContactSafely(context: Context, query: String): ContactResolutionOutcome {
        val cleaned = query.trim()
        if (cleaned.length < 2) {
            return ContactResolutionOutcome.InvalidQuery(
                "Please provide a specific contact name or phone number to search."
            )
        }
        if (!isContactsPermissionGranted(context)) {
            return ContactResolutionOutcome.PermissionRequired(
                "Contacts permission is required to look up '$cleaned'. Grant Contacts Access in Tools → Permissions."
            )
        }
        val matches = searchContacts(context, cleaned, limit = 6)
        return resolveFromCandidates(cleaned, matches)
    }

    fun searchContacts(context: Context, query: String, limit: Int = 5): List<ContactMatch> {
        if (!isContactsPermissionGranted(context)) return emptyList()
        val trimmed = query.trim()
        // Never dump the entire contact book on an empty query
        if (trimmed.length < 2) return emptyList()

        val safeLimit = limit.coerceIn(1, 5)
        val results = mutableListOf<ContactMatch>()
        val seenKeys = HashSet<String>()

        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        val selection =
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ? OR ${ContactsContract.CommonDataKinds.Phone.NUMBER} LIKE ?"
        val selectionArgs = arrayOf("%$trimmed%", "%$trimmed%")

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
                while (cursor.moveToNext() && results.size < safeLimit) {
                    val name = if (nameCol >= 0) cursor.getString(nameCol)?.trim().orEmpty() else ""
                    val number = if (numCol >= 0) cursor.getString(numCol)?.trim().orEmpty() else ""
                    if (number.isBlank()) continue
                    val digits = number.replace(Regex("[^0-9+]"), "")
                    if (digits.isBlank()) continue
                    val dedupKey = "${name.lowercase(Locale.US)}|$digits"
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
 * Scoped-storage Android Gallery & Photo search/share helper using [MediaStore.Images.Media]
 * and temporary `content://` URI read grants. Never exposes raw filesystem paths or EXIF/GPS metadata.
 */
object MediaGalleryHelper {

    fun isSafeContentUri(uriString: String?): Boolean {
        val trimmed = uriString?.trim().orEmpty()
        if (!trimmed.startsWith("content://", ignoreCase = true)) return false
        if (trimmed.contains("..")) return false
        return trimmed.length in 12..512
    }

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
        limit: Int = 5
    ): List<GalleryPhotoMatch> {
        if (!isPhotosPermissionGranted(context)) return emptyList()
        val trimmed = query.trim().lowercase(Locale.US)
        val safeLimit = limit.coerceIn(1, 8)
        val results = mutableListOf<GalleryPhotoMatch>()
        val formatter = SimpleDateFormat("MMM d, yyyy HH:mm", Locale.getDefault())

        // Minimal non-sensitive projection: no DATA filesystem path, no GPS LATITUDE/LONGITUDE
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
                while (cursor.moveToNext() && results.size < safeLimit && scanned < 200) {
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
                        displayName.lowercase(Locale.US).contains(trimmed) ||
                        bucket.lowercase(Locale.US).contains(trimmed) ||
                        formattedDate.lowercase(Locale.US).contains(trimmed)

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
        if (!isSafeContentUri(uriString)) return false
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
        if (!isSafeContentUri(uriString)) {
            return false to "Only scoped Android content:// photo URIs may be shared."
        }
        val appCtx = context.applicationContext
        val uri = try {
            Uri.parse(uriString)
        } catch (_: Exception) {
            return false to "Invalid photo URI."
        }
        val targetPkg = when (targetAppName.trim().lowercase(Locale.US)) {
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
                true to "Opened ${targetAppName.ifBlank { "target app" }} share composer with your selected photo."
            } else {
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
                true to "Opened Android share sheet with your selected photo."
            }
        } catch (e: Exception) {
            false to (e.localizedMessage ?: "Unable to share photo.")
        }
    }
}
