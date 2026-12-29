package com.gushypushy.diffusereborn

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import java.util.Locale

data class PaletteSnapshot(
    val id: String,
    val title: String,
    val artist: String,
    val colors: List<Int>,
    val timestampMs: Long
)

/**
 * Thread-safe store for recent track palettes (up to [MAX_HISTORY]) and an optional pinned vibe.
 *
 * When a vibe is pinned, [DiffuseWallpaperService], [DiffusePreviewView], [DeskModeController],
 * and [DiffuseAppWidgetProvider] lock onto that palette/artwork even when music stops or switches
 * to podcasts/videos, while smoothly crossfading using the user's chosen [TransitionStyle].
 */
object PaletteHistoryStore {

    private const val PREFS_NAME = "diffuse_palette_history"
    private const val KEY_HISTORY = "history_v1"
    private const val KEY_PINNED = "pinned_v1"
    const val MAX_HISTORY = 12
    private const val ART_CACHE_PX = 128

    private val lock = Any()
    private var loaded = false
    private val historyList = ArrayList<PaletteSnapshot>(MAX_HISTORY)
    private val artCache = LinkedHashMap<String, Bitmap>(MAX_HISTORY + 1, 0.75f, true)

    @Volatile var pinnedSnapshot: PaletteSnapshot? = null
        private set

    @Volatile var pinnedArtwork: Bitmap? = null
        private set

    @Volatile var stateVersion: Long = 0L
        private set

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val rawHistory = prefs.getString(KEY_HISTORY, null)
            historyList.clear()
            if (!rawHistory.isNullOrBlank()) {
                historyList.addAll(deserializeHistory(rawHistory))
            }
            val rawPinned = prefs.getString(KEY_PINNED, null)
            pinnedSnapshot = rawPinned?.let { deserializeSnapshot(it) }
            pinnedArtwork = pinnedSnapshot?.let { artCache[it.id]?.takeUnless { b -> b.isRecycled } }
            loaded = true
            stateVersion++
        }
    }

    fun getHistory(context: Context): List<PaletteSnapshot> {
        ensureLoaded(context)
        synchronized(lock) {
            return historyList.toList()
        }
    }

    fun getPinned(context: Context): PaletteSnapshot? {
        ensureLoaded(context)
        return pinnedSnapshot
    }

    fun getCachedArtwork(id: String): Bitmap? {
        synchronized(lock) {
            return artCache[id]?.takeUnless { it.isRecycled }
        }
    }

    /** Drops non-pinned thumbnail bitmaps under system memory pressure while preserving text history. */
    fun trimArtworkCache() {
        synchronized(lock) {
            val pinnedId = pinnedSnapshot?.id
            val it = artCache.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (entry.key != pinnedId) it.remove()
            }
        }
    }

    /**
     * Records a newly resolved track palette into history. Ignores placeholder waiting states and
     * flat neutral default palettes.
     */
    fun recordTrack(
        context: Context,
        title: String,
        artist: String,
        colors: List<Int>,
        artwork: Bitmap?
    ) {
        ensureLoaded(context)
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        if (cleanTitle.isBlank() ||
            cleanTitle == "Diffuse Reborn" ||
            cleanTitle == "Waiting for music..." ||
            colors.isEmpty()
        ) {
            return
        }
        val normalizedColors = normalizeColors(colors)
        if (normalizedColors.distinct().size <= 1 && normalizedColors.first() == Color.LTGRAY) {
            return
        }

        val id = buildSnapshotId(cleanTitle, cleanArtist)
        val snapshot = PaletteSnapshot(
            id = id,
            title = cleanTitle,
            artist = if (cleanArtist == "Waiting for music...") "" else cleanArtist,
            colors = normalizedColors,
            timestampMs = System.currentTimeMillis()
        )

        val scaledArt = artwork?.takeUnless { it.isRecycled }?.let { src ->
            runCatching { Bitmap.createScaledBitmap(src, ART_CACHE_PX, ART_CACHE_PX, true) }.getOrNull()
        }

        val serialized: String
        synchronized(lock) {
            val updated = upsertHistory(historyList, snapshot, MAX_HISTORY)
            historyList.clear()
            historyList.addAll(updated)
            if (scaledArt != null) {
                artCache[id] = scaledArt
                while (artCache.size > MAX_HISTORY) {
                    val pinnedId = pinnedSnapshot?.id
                    val evictKey = artCache.keys.firstOrNull { it != pinnedId } ?: break
                    artCache.remove(evictKey)
                }
            }
            // Refresh pinned artwork cache if the user pinned this track before restart.
            if (pinnedSnapshot?.id == id && scaledArt != null) {
                pinnedArtwork = scaledArt
            }
            serialized = serializeHistory(historyList)
            stateVersion++
        }

        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_HISTORY, serialized)
            .apply()
    }

    fun pin(context: Context, snapshot: PaletteSnapshot) {
        ensureLoaded(context)
        val encoded = serializeSnapshot(snapshot)
        synchronized(lock) {
            pinnedSnapshot = snapshot
            pinnedArtwork = artCache[snapshot.id]?.takeUnless { it.isRecycled }
            stateVersion++
        }
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PINNED, encoded)
            .apply()
        notifyChanged(context)
    }

    fun unpin(context: Context) {
        ensureLoaded(context)
        if (pinnedSnapshot == null) return
        synchronized(lock) {
            pinnedSnapshot = null
            pinnedArtwork = null
            stateVersion++
        }
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_PINNED)
            .apply()
        notifyChanged(context)
    }

    fun togglePin(context: Context, snapshot: PaletteSnapshot): Boolean {
        ensureLoaded(context)
        return if (pinnedSnapshot?.id == snapshot.id) {
            unpin(context)
            false
        } else {
            pin(context, snapshot)
            true
        }
    }

    fun clearHistory(context: Context) {
        ensureLoaded(context)
        synchronized(lock) {
            historyList.clear()
            artCache.clear()
            pinnedSnapshot = null
            pinnedArtwork = null
            stateVersion++
        }
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .apply()
        notifyChanged(context)
    }

    private fun notifyChanged(context: Context) {
        val appCtx = context.applicationContext
        val intent = Intent(MusicListenerService.ACTION_METADATA_CHANGED).setPackage(appCtx.packageName)
        runCatching { appCtx.sendBroadcast(intent) }
        runCatching { DiffuseAppWidgetProvider.requestUpdate(appCtx) }
    }

    // --- Pure JVM-testable helpers ---

    internal fun buildSnapshotId(title: String, artist: String): String {
        val t = title.trim().lowercase(Locale.US)
        val a = artist.trim().lowercase(Locale.US)
        return "$t|$a"
    }

    internal fun normalizeColors(colors: List<Int>): List<Int> {
        if (colors.isEmpty()) return listOf(0xFF244898.toInt(), 0xFF48A8E8.toInt(), 0xFF804CCE.toInt(), 0xFFE06A94.toInt(), 0xFF34C4B8.toInt())
        val out = colors.take(5).toMutableList()
        while (out.size < 5) out.add(out.first())
        return out
    }

    internal fun upsertHistory(
        existing: List<PaletteSnapshot>,
        incoming: PaletteSnapshot,
        maxSize: Int = MAX_HISTORY
    ): List<PaletteSnapshot> {
        val normalized = incoming.copy(colors = normalizeColors(incoming.colors))
        val result = ArrayList<PaletteSnapshot>(maxSize)
        result.add(normalized)
        for (item in existing) {
            if (item.id == normalized.id) continue
            if (result.size >= maxSize) break
            result.add(item)
        }
        return result
    }

    internal fun serializeHistory(items: List<PaletteSnapshot>): String {
        return items.joinToString("\n") { serializeSnapshot(it) }
    }

    internal fun deserializeHistory(raw: String): List<PaletteSnapshot> {
        if (raw.isBlank()) return emptyList()
        val out = ArrayList<PaletteSnapshot>(MAX_HISTORY)
        for (line in raw.split('\n')) {
            if (line.isBlank()) continue
            val snap = deserializeSnapshot(line) ?: continue
            out.add(snap)
            if (out.size >= MAX_HISTORY) break
        }
        return out
    }

    internal fun serializeSnapshot(s: PaletteSnapshot): String {
        val colorHex = normalizeColors(s.colors).joinToString(",") { Integer.toHexString(it) }
        return listOf(
            escape(s.id),
            escape(s.title),
            escape(s.artist),
            colorHex,
            s.timestampMs.toString()
        ).joinToString("\t")
    }

    internal fun deserializeSnapshot(line: String): PaletteSnapshot? {
        val parts = line.split('\t')
        if (parts.size < 5) return null
        val id = unescape(parts[0])
        val title = unescape(parts[1])
        val artist = unescape(parts[2])
        val colors = parts[3].split(',').mapNotNull { hex ->
            hex.trim().takeIf { it.isNotEmpty() }?.toLongOrNull(16)?.toInt()
        }
        if (id.isBlank() || title.isBlank() || colors.isEmpty()) return null
        val ts = parts[4].toLongOrNull() ?: 0L
        return PaletteSnapshot(id, title, artist, normalizeColors(colors), ts)
    }

    private fun escape(s: String): String {
        val sb = StringBuilder(s.length)
        for (ch in s) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '\t' -> sb.append("\\t")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun unescape(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    '\\' -> sb.append('\\')
                    't' -> sb.append('\t')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    else -> sb.append(s[i + 1])
                }
                i += 2
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }
}
