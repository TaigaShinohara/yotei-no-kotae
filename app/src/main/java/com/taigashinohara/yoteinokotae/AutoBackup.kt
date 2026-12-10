package com.taigashinohara.yoteinokotae

import java.io.File

/**
 * Automatic backups (USE-01, docs/REVIEW_USABLE_v1.md): once a day
 * the app snapshots everything a manual backup carries (the
 * [BackupCodec] document) into filesDir/autobackup/, keeping the
 * newest [KEEP] generations. Until v0.13.0 the only backup was the
 * manual export in settings, so a broken phone, a mistaken
 * uninstall, or a bad restore could take every event with it and
 * the user had no way to notice.
 *
 * The generations live in the app's internal storage: they protect
 * against app-level accidents and bad restores, not against losing
 * the phone itself — the settings screen says so, and the manual
 * export remains the way out of the device. A snapshot is also
 * taken right before any full restore is applied, so a restore can
 * itself be undone from the same list.
 */
object AutoBackup {
    const val KEEP = 7
    const val INTERVAL_MILLIS: Long = 24L * 60 * 60 * 1000L
    private const val PREFIX = "auto-"
    private const val SUFFIX = ".json"

    fun dir(filesDir: File): File = File(filesDir, "autobackup")

    /** Generations on disk, newest first: (written-at millis, file). */
    fun generations(dir: File): List<Pair<Long, File>> {
        val files = dir.listFiles() ?: return emptyList()
        return files.mapNotNull { f ->
            val name = f.name
            if (!name.startsWith(PREFIX) || !name.endsWith(SUFFIX)) null
            else name.removePrefix(PREFIX).removeSuffix(SUFFIX).toLongOrNull()?.let { it to f }
        }.sortedByDescending { it.first }
    }

    /**
     * Write a generation when the newest one is at least a day old
     * (or none exists). Returns true when a snapshot was written.
     */
    fun maybeDaily(dir: File, nowMillis: Long, data: () -> BackupData): Boolean {
        val newest = generations(dir).firstOrNull()?.first
        if (newest != null && nowMillis - newest < INTERVAL_MILLIS) return false
        return write(dir, nowMillis, data())
    }

    /** Write a generation unconditionally (before a restore). */
    fun snapshot(dir: File, nowMillis: Long, data: BackupData): Boolean =
        write(dir, nowMillis, data)

    /** Parse a generation back; null when it is not one of ours. */
    fun read(file: File): BackupData? =
        try { BackupCodec.parse(file.readText()) } catch (e: Exception) { null }

    private fun write(dir: File, nowMillis: Long, data: BackupData): Boolean {
        return try {
            dir.mkdirs()
            val text = BackupCodec.export(data)
            val target = File(dir, "$PREFIX$nowMillis$SUFFIX")
            val tmp = File(dir, "$PREFIX$nowMillis.tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(target)) {
                target.writeText(text)
                tmp.delete()
            }
            prune(dir)
            true
        } catch (e: Exception) { false }
    }

    private fun prune(dir: File) {
        for ((_, f) in generations(dir).drop(KEEP)) {
            try { f.delete() } catch (e: Exception) { /* best-effort */ }
        }
    }
}
