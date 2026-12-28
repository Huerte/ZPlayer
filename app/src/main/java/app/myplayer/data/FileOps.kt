// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Changes to real files. Every function returns an error message, or null when it worked. */
class FileOps(private val context: Context, private val db: Db, private val library: Library) {

    /** True when the app may rename, move and delete the user's files. */
    fun canWrite() = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
    else context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    private fun rescan(vararg paths: String) = MediaScannerConnection.scanFile(context, paths, null) { _, _ -> library.refresh() }

    fun rename(m: Media, newTitle: String): String? {
        val name = newTitle.trim()
        if (name.isEmpty()) return "Enter a name."
        if (name.any { it in "/\\:*?\"<>|" }) return "A name can't contain / \\ : * ? \" < > |"
        val from = File(m.path)
        val ext = from.extension
        val to = File(from.parentFile, if (ext.isEmpty()) name else "$name.$ext")
        if (to.path == from.path) return null
        if (to.exists() && !to.path.equals(from.path, true)) return "There is already a file with this name."
        if (!from.renameTo(to)) return "Couldn't rename this file."
        db.pathChanged(from.path, to.path)
        rescan(from.path, to.path)
        return null
    }

    fun renameFolder(path: String, newName: String): String? {
        val name = newName.trim()
        if (name.isEmpty() || name.any { it in "/\\:*?\"<>|" }) return "A name can't be empty or contain / \\ : * ? \" < > |"
        val from = File(path)
        val to = File(from.parentFile, name)
        if (to.path == from.path) return null
        if (to.exists()) return "There is already a file with this name."
        if (path == volumeRoot(path).path || !from.renameTo(to)) return "Couldn't rename this folder."
        val files = to.walkTopDown().filter { it.isFile }.map { it.path }.toList()
        files.forEach { db.pathChanged(path + it.removePrefix(to.path), it) }
        rescan(*(files.map { path + it.removePrefix(to.path) } + files).toTypedArray())
        return null
    }

    fun trash(items: List<Media>): String? {
        var failed = 0
        for (m in items) {
            val from = File(m.path)
            // Stay on the same storage volume so the move is instant and can't run out of space.
            val dir = File(volumeRoot(from.path), TRASH).apply { mkdirs(); runCatching { File(this, ".nomedia").createNewFile() } }
            val to = unique(File(dir, "${System.currentTimeMillis()}_${from.name}"))
            if (from.renameTo(to)) {
                db.addTrash(to.path, from.path, m.size, System.currentTimeMillis())
                rescan(from.path)
            } else failed++
        }
        return if (failed == 0) null else "$failed of ${items.size} couldn't be moved to Trash."
    }

    fun restore(t: TrashItem): String? {
        val from = File(t.path)
        if (!from.exists()) { db.removeTrash(t.id); return "This file is no longer there." }
        val to = unique(File(t.original).apply { parentFile?.mkdirs() })
        if (!from.renameTo(to)) return "Couldn't restore this file."
        db.removeTrash(t.id)
        rescan(to.path)
        return null
    }

    fun deleteForever(t: TrashItem): String? {
        val f = File(t.path)
        if (f.exists() && !f.delete()) return "Couldn't delete this file."
        db.removeTrash(t.id)
        return null
    }

    /** Files stay in Trash for 30 days, as the Trash screen says. */
    fun purgeOldTrash(now: Long = System.currentTimeMillis()) {
        if (canWrite()) db.trash().filter { now - it.time > KEEP_DAYS * 86_400_000L }.forEach { deleteForever(it) }
    }

    /** Groups of identical files: same size first, then the same content at the start, middle and end. */
    fun duplicates(list: List<Media>): List<List<Media>> = list.groupBy { it.size }.values.filter { it.size > 1 }
        .flatMap { same -> same.groupBy { runCatching { fingerprint(File(it.path)) }.getOrDefault(it.path) }.values }
        .filter { it.size > 1 }

    private fun fingerprint(f: File): String = RandomAccessFile(f, "r").use { r ->
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(256 * 1024)
        for (at in listOf(0L, f.length() / 2, maxOf(0L, f.length() - buf.size))) {
            r.seek(at)
            val n = r.read(buf)
            if (n > 0) md.update(buf, 0, n)
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val TRASH = ".MyPlayerTrash"
        const val KEEP_DAYS = 30

        fun volumeRoot(path: String): File {
            val main = Environment.getExternalStorageDirectory().path
            return File(if (path.startsWith("$main/")) main else path.split('/').take(3).joinToString("/"))
        }

        fun unique(f: File): File {
            if (!f.exists()) return f
            val ext = if (f.extension.isEmpty()) "" else ".${f.extension}"
            return generateSequence(1) { it + 1 }.map { File(f.parentFile, "${f.nameWithoutExtension} ($it)$ext") }.first { !it.exists() }
        }
    }
}
