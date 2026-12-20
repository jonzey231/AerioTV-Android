package com.aeriotv.android.core.network

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * TMDB ids tagged with a holiday's keywords, kept on disk. Walking TMDB for them takes about
 * 15 s on a TV (up to 80 pages), and an in-memory copy paid that again on every app start, so
 * a collection opened slowly each time. Tags change rarely, so a week-old list is still good.
 */
@Singleton
class KeywordIdsCache(private val dir: File, private val now: () -> Long = System::currentTimeMillis) {

    @Inject constructor(@ApplicationContext context: Context) : this(File(context.filesDir, "tmdb-keywords"))

    suspend fun get(key: String): Set<String>? = withContext(Dispatchers.IO) {
        val file = fileOf(key)
        if (!file.exists() || now() - file.lastModified() > MAX_AGE_MS) return@withContext null
        runCatching { file.readLines().filter { it.isNotBlank() }.toCollection(LinkedHashSet()) }
            .getOrNull()?.takeIf { it.isNotEmpty() }
    }

    suspend fun put(key: String, ids: Set<String>) = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext
        runCatching {
            dir.mkdirs()
            val tmp = File(dir, fileOf(key).name + ".tmp")
            tmp.writeText(ids.joinToString("\n"))
            tmp.renameTo(fileOf(key))
        }
        Unit
    }

    fun clear() {
        runCatching { dir.listFiles()?.forEach { it.delete() } }
    }

    private fun fileOf(key: String) = File(dir, "k" + Integer.toHexString(key.hashCode()) + ".txt")

    companion object {
        const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
    }
}
