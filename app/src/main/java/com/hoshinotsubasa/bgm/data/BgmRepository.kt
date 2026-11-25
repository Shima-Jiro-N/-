package com.hoshinotsubasa.bgm.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

data class ImportResult(val importedTracks: List<BgmTrack>, val skippedCount: Int, val errorMessage: String? = null)

object BgmRepository {
    fun importAudioFiles(context: Context, uris: List<Uri>, existingTracks: List<BgmTrack>): ImportResult {
        val poolDir = File(context.filesDir, "bgm/pool").apply { mkdirs() }
        val imported = mutableListOf<BgmTrack>()
        var skipped = 0
        for (uri in uris) {
            val displayName = queryDisplayName(context, uri) ?: "audio.mp3"
            val mime = context.contentResolver.getType(uri)?.lowercase() ?: ""
            val lower = displayName.lowercase()
            val format = when {
                lower.endsWith(".mp3") || mime.contains("mpeg") || mime.contains("mp3") -> "MP3"
                lower.endsWith(".wav") || mime.contains("wav") || mime.contains("wave") -> "WAV"
                else -> null
            }
            if (format == null) { skipped++; continue }
            val safeName = displayName.replace('/', '_').replace('\\', '_')
            val tempFile = File(poolDir, "tmp_${System.nanoTime()}")
            val digest = MessageDigest.getInstance("SHA-256")
            try {
                val input = context.contentResolver.openInputStream(uri) ?: run { skipped++; continue }
                input.use { ins ->
                    FileOutputStream(tempFile).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = ins.read(buf); if (n < 0) break
                            digest.update(buf, 0, n); out.write(buf, 0, n)
                        }
                    }
                }
                val hash16 = digest.digest().joinToString("") { "%02x".format(it) }.take(16)
                val targetFile = File(poolDir, "${hash16}_${safeName}")
                if (targetFile.exists()) tempFile.delete()
                else if (!tempFile.renameTo(targetFile)) { tempFile.delete(); skipped++; continue }
                val dup = existingTracks.any { it.filePath == targetFile.absolutePath } || imported.any { it.filePath == targetFile.absolutePath }
                if (!dup) {
                    imported.add(BgmTrack(hash16, displayName.substringBeforeLast('.', displayName), displayName, targetFile.absolutePath, format, System.currentTimeMillis()))
                }
            } catch (e: Exception) {
                tempFile.delete()
                return ImportResult(imported, skipped, e.message ?: "取り込みエラー")
            }
        }
        return ImportResult(imported, skipped)
    }

    fun deleteTrackFile(context: Context, track: BgmTrack) {
        try {
            val root = File(context.filesDir, "bgm").canonicalPath
            val target = File(track.filePath).canonicalFile
            if (target.path.startsWith(root + File.separator) && target.isFile) target.delete()
        } catch (_: Exception) {}
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (_: Exception) { null }
}
