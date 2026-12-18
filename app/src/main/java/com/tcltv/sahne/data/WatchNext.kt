package com.tcltv.sahne.data

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.tv.TvContract.WatchNextPrograms
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URISyntaxException
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * The TV's shared "Watch Next" list, where apps such as HBO Max publish what to continue. Apps write to Android's TV
 * provider for the system launcher; with the TV listings permission the provider lets other apps read the rows that
 * the publishing app left searchable, which is the default. Kept apart from [MediaHistory]: nothing here is stored
 * except each app's cover, which the provider only gives as a link.
 */
class WatchNext(context: Context) {

    private val appContext = context.applicationContext
    private val resolver = appContext.contentResolver
    private val dir = File(appContext.filesDir, "watch_next")
    private val coverSources = ConcurrentHashMap<String, String>()
    private val access = MutableStateFlow(hasAccess())
    private val prefs = appContext.getSharedPreferences("watch_next", Context.MODE_PRIVATE)

    /** Items last engaged with before this time stay hidden: "Clear last played" can't delete other apps' rows. */
    private val clearedAt = MutableStateFlow(prefs.getLong(KEY_CLEARED_AT, 0L))

    /** False on TVs whose TV provider doesn't define the permission, where nothing could ever grant it. */
    fun isOffered(): Boolean = try {
        appContext.packageManager.getPermissionInfo(PERMISSION, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    /** Hides everything in the list now and deletes the saved covers; items played from here on show again. */
    fun clear() {
        val now = System.currentTimeMillis()
        prefs.edit().putLong(KEY_CLEARED_AT, now).apply()
        clearedAt.value = now
        coverSources.clear()
        dir.listFiles()?.forEach { it.delete() }
    }

    fun hasAccess(): Boolean =
        appContext.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** Rechecks the permission, which the user grants in a system dialog or the app's settings screen. */
    fun onAccessChanged() {
        access.value = hasAccess()
    }

    /** Each app's newest item to continue, keyed by package; empty without the permission. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val entries: Flow<Map<String, LastPlayed>> = combine(access, clearedAt, ::Pair).flatMapLatest { (granted, cleared) ->
        if (granted) changes().map { read(cleared) } else flowOf(emptyMap())
    }.flowOn(Dispatchers.IO)

    /**
     * The app's own screen for the item, or null when the link is missing, broken or would open another app: the link
     * comes from the publishing app, so it may only start that app, and never with extra flags or a selector.
     */
    fun intentFor(entry: LastPlayed): Intent? {
        val uri = entry.intentUri ?: return null
        val intent = try {
            Intent.parseUri(uri, Intent.URI_INTENT_SCHEME)
        } catch (e: URISyntaxException) {
            return null
        }
        intent.selector = null
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        intent.setPackage(entry.packageName)
        intent.component?.let { if (it.packageName != entry.packageName) return null }
        val target = appContext.packageManager.resolveActivity(intent, 0)?.activityInfo ?: return null
        return intent.takeIf { target.packageName == entry.packageName && target.exported }
    }

    private fun changes(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }
        }
        trySend(Unit)
        resolver.registerContentObserver(WatchNextPrograms.CONTENT_URI, true, observer)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }.conflate()

    private fun read(clearedBefore: Long): Map<String, LastPlayed> {
        val rows = try {
            // The provider refuses a selection from apps that can't read every row, so filtering happens here.
            resolver.query(WatchNextPrograms.CONTENT_URI, PROJECTION, null, null, null)?.use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val pkg = c.getString(0) ?: continue
                        val title = c.getString(1)?.takeIf { it.isNotBlank() } ?: continue
                        val type = if (c.isNull(8)) WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE else c.getInt(8)
                        if (pkg == appContext.packageName || type !in SHOWN_TYPES) continue
                        if (!c.isNull(9) && c.getInt(9) == 0) continue
                        add(
                            Row(
                                packageName = pkg,
                                title = title,
                                // Some apps repeat the title as the episode title.
                                subtitle = c.getString(2)?.takeIf { it.isNotBlank() && it.trim() != title.trim() },
                                cover = c.getString(3)?.takeIf { it.isNotBlank() },
                                square = !c.isNull(4) && c.getInt(4) == WatchNextPrograms.ASPECT_RATIO_1_1,
                                positionMs = if (c.isNull(5)) -1 else c.getLong(5),
                                durationMs = if (c.isNull(6)) -1 else c.getLong(6),
                                engagedAt = if (c.isNull(7)) 0 else c.getLong(7),
                                intentUri = c.getString(10)?.takeIf { it.isNotBlank() },
                                type = type,
                            ),
                        )
                    }
                }
            }.orEmpty()
        } catch (e: SecurityException) {
            Log.w(TAG, "Watch Next is closed to Matinee: ${e.message}")
            return emptyMap()
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "TV provider has no Watch Next: ${e.message}")
            return emptyMap()
        }
        // One card per app, like the media session history: something half watched beats a next episode.
        return rows.filter { it.engagedAt > clearedBefore }.groupBy { it.packageName }.mapValues { (pkg, items) ->
            val row = items.sortedWith(
                compareBy<Row> { it.type != WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE }.thenByDescending { it.engagedAt },
            ).first()
            LastPlayed(
                packageName = pkg,
                title = row.title,
                subtitle = row.subtitle,
                artworkPath = row.cover?.let { cover(pkg, it) }?.path,
                artworkIsSquare = row.square,
                positionMs = row.positionMs,
                durationMs = if (row.durationMs > 0) row.durationMs else -1,
                updatedAt = row.engagedAt,
                intentUri = row.intentUri,
            )
        }
    }

    /** The app's cover as a local file, fetched again only when the app points to a different picture. */
    private fun cover(packageName: String, source: String): File? {
        val file = File(dir, "$packageName.jpg")
        if (coverSources[packageName] == source && file.isFile) return file
        val bitmap = try {
            open(Uri.parse(source))?.use { input -> decodeScaled(input.readCapped()) }
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't fetch a Watch Next cover: ${e.message}")
            null
        } catch (e: SecurityException) {
            Log.w(TAG, "Watch Next cover is closed to Matinee: ${e.message}")
            null
        } ?: return null
        return try {
            dir.mkdirs()
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            coverSources[packageName] = source
            file
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't save a Watch Next cover", e)
            null
        }
    }

    private fun open(uri: Uri): InputStream? = when (uri.scheme) {
        "https", "http" -> (URL(uri.toString()).openConnection() as HttpURLConnection).run {
            connectTimeout = NETWORK_TIMEOUT_MS
            readTimeout = NETWORK_TIMEOUT_MS
            if (responseCode != HttpURLConnection.HTTP_OK) {
                disconnect()
                throw IOException("HTTP $responseCode")
            }
            if (contentLengthLong > MAX_COVER_BYTES) {
                disconnect()
                throw IOException("cover too large")
            }
            inputStream
        }
        ContentResolver.SCHEME_CONTENT, ContentResolver.SCHEME_ANDROID_RESOURCE -> resolver.openInputStream(uri)
        else -> null
    }

    private fun InputStream.readCapped(): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = read(buffer)
            if (read < 0) return out.toByteArray()
            if (out.size() + read > MAX_COVER_BYTES) throw IOException("cover too large")
            out.write(buffer, 0, read)
        }
    }

    private fun decodeScaled(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= MAX_COVER_WIDTH) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private data class Row(
        val packageName: String,
        val title: String,
        val subtitle: String?,
        val cover: String?,
        val square: Boolean,
        val positionMs: Long,
        val durationMs: Long,
        val engagedAt: Long,
        val intentUri: String?,
        val type: Int,
    )

    companion object {
        /** A runtime permission the TV provider defines; the public SDK has no constant for it. */
        const val PERMISSION = "android.permission.READ_TV_LISTINGS"
        private const val TAG = "WatchNext"
        private const val KEY_CLEARED_AT = "cleared_at"
        private const val NETWORK_TIMEOUT_MS = 10_000
        private const val MAX_COVER_BYTES = 8L * 1024 * 1024
        private const val MAX_COVER_WIDTH = 640
        private val SHOWN_TYPES = setOf(WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE, WatchNextPrograms.WATCH_NEXT_TYPE_NEXT)
        private val PROJECTION = arrayOf(
            WatchNextPrograms.COLUMN_PACKAGE_NAME,
            WatchNextPrograms.COLUMN_TITLE,
            WatchNextPrograms.COLUMN_EPISODE_TITLE,
            WatchNextPrograms.COLUMN_POSTER_ART_URI,
            WatchNextPrograms.COLUMN_POSTER_ART_ASPECT_RATIO,
            WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS,
            WatchNextPrograms.COLUMN_DURATION_MILLIS,
            WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS,
            WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE,
            WatchNextPrograms.COLUMN_BROWSABLE,
            WatchNextPrograms.COLUMN_INTENT_URI,
        )
    }
}
