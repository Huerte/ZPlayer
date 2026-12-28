// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.data

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Base64
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The private folder. Files are encrypted with a random master key, which is itself stored twice:
 * locked by this phone's Keystore for daily use, and locked by the recovery code next to the files,
 * so they can still be opened after a reinstall.
 */
class Vault(private val context: Context, private val prefs: Prefs, private val library: Library) {
    private val dir get() = File(Environment.getExternalStorageDirectory(), DIR)
    private val recoveryFile get() = File(dir, "recovery.json")
    @Volatile private var master: ByteArray? = null

    val hasPin get() = prefs.pinHash.isNotEmpty()
    /** Files from an earlier install are here, but this install has no key for them yet. */
    val needsRecovery get() = !hasPin && recoveryFile.exists()

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.NO_WRAP)

    // PIN

    fun setPin(pin: String) {
        val salt = VaultFile.randomBytes(16)
        prefs.pinSalt = b64(salt)
        prefs.pinHash = b64(VaultFile.pbkdf2(pin, salt))
        prefs.pinFails = 0
        prefs.pinLockedUntil = "0"
    }

    fun lockedForMs() = (prefs.pinLockedUntil.toLong() - System.currentTimeMillis()).coerceIn(0, 3_600_000)

    /** Five wrong tries cause a wait that doubles each time, up to an hour. */
    fun checkPin(pin: String): Boolean {
        if (lockedForMs() > 0) return false
        if (MessageDigest.isEqual(VaultFile.pbkdf2(pin, unb64(prefs.pinSalt)), unb64(prefs.pinHash))) {
            prefs.pinFails = 0
            return true
        }
        prefs.pinFails++
        if (prefs.pinFails >= 5) prefs.pinLockedUntil = (System.currentTimeMillis() + minOf(3_600_000L, 30_000L shl minOf(prefs.pinFails - 5, 7))).toString()
        return false
    }

    // Keys

    private fun keystoreKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("vault", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder("vault", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            generateKey()
        }
    }

    private fun storeMaster(m: ByteArray) {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, keystoreKey()) }
        // commit, not apply: losing this key would cost the user a trip through the recovery code.
        prefs.sp.edit().putString("vaultKey", b64(c.iv) + ":" + b64(c.doFinal(m))).commit()
        master = m
    }

    private fun master(): ByteArray = master ?: synchronized(this) {
        val (iv, data) = (prefs.sp.getString("vaultKey", null) ?: throw IOException("Private folder isn't set up")).split(':').map(::unb64)
        Cipher.getInstance("AES/GCM/NoPadding").run { init(Cipher.DECRYPT_MODE, keystoreKey(), GCMParameterSpec(128, iv)); doFinal(data) }.also { master = it }
    }

    /** First-time setup. Returns the recovery code, which is shown once and never stored in readable form. */
    fun create(pin: String): String {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Couldn't create the private folder")
        File(dir, ".nomedia").createNewFile()
        val m = VaultFile.randomBytes(32)
        val code = newRecoveryCode(m)
        storeMaster(m)
        setPin(pin)
        return code
    }

    /** Replaces the recovery code; the old one stops working. */
    fun newRecoveryCode(m: ByteArray = master()): String {
        val alphabet = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
        val r = java.security.SecureRandom()
        val code = (1..20).map { alphabet[r.nextInt(alphabet.length)] }.joinToString("").chunked(5).joinToString("-")
        val salt = VaultFile.randomBytes(16)
        val iv = VaultFile.randomBytes(12)
        val sealed = VaultFile.gcm(Cipher.ENCRYPT_MODE, SecretKeySpec(VaultFile.pbkdf2(plain(code), salt), "AES"), iv, m)
        val tmp = File(dir, "recovery.tmp")
        tmp.writeText(JSONObject().put("salt", b64(salt)).put("iv", b64(iv)).put("key", b64(sealed)).toString())
        if (!tmp.renameTo(recoveryFile)) throw IOException("Couldn't save the recovery file")
        return code
    }

    /** Opens an existing folder with the recovery code and sets a new PIN. False when the code is wrong. */
    fun recover(code: String, newPin: String): Boolean {
        val j = JSONObject(recoveryFile.readText())
        val m = try {
            VaultFile.gcm(Cipher.DECRYPT_MODE, SecretKeySpec(VaultFile.pbkdf2(plain(code), unb64(j.getString("salt"))), "AES"), unb64(j.getString("iv")), unb64(j.getString("key")))
        } catch (_: java.security.GeneralSecurityException) { return false }
        storeMaster(m)
        setPin(newPin)
        return true
    }

    private fun plain(code: String) = code.uppercase().filter(Char::isLetterOrDigit)

    // Files

    fun list(): List<Media> = dir.listFiles { f -> f.extension == "mpv" }.orEmpty().mapNotNull { f ->
        runCatching {
            VaultFile.Reader(f, master()).use { r ->
                Media(Uri.parse("vault://file/${f.name}"), f.path, r.meta.name, r.size, r.meta.duration, r.meta.added, false, customKey = "v${f.name}")
            }
        }.getOrNull()
    }.sortedByDescending { it.date }

    fun open(uri: Uri) = VaultFile.Reader(File(dir, uri.lastPathSegment!!.substringAfterLast('/')), master())

    /** Encrypts, verifies, then removes the original. If removal fails the encrypted copy is dropped and nothing has changed. */
    fun lock(m: Media, onProgress: (Float) -> Unit): String? {
        val src = File(m.path)
        if (dir.usableSpace < src.length() + 50_000_000) return "Not enough free storage to lock ${m.name}."
        val target = File(dir, VaultFile.randomBytes(12).joinToString("") { "%02x".format(it) } + ".mpv")
        return try {
            src.inputStream().use { VaultFile.encrypt(master(), it, target, VaultMeta(m.name, m.path, m.duration, System.currentTimeMillis())) { n -> onProgress(n.toFloat() / src.length()) } }
            if (!src.delete()) { target.delete(); return "Couldn't lock ${m.name}: the original can't be removed." }
            Thumbs.drop(context, m)
            rescan(src.path)
            null
        } catch (e: Exception) { "Couldn't lock ${m.name}: ${e.message}" }
    }

    fun unlock(m: Media, onProgress: (Float) -> Unit): String? {
        val file = File(m.path)
        var tmp: File? = null
        return try {
            open(m.uri).use { r ->
                if (dir.usableSpace < r.size + 50_000_000) return "Not enough free storage to unlock ${m.name}."
                var folder = File(r.meta.original).parentFile
                if (folder == null || (!folder.isDirectory && !folder.mkdirs())) folder = File(Environment.getExternalStorageDirectory(), "Movies").apply { mkdirs() }
                val target = FileOps.unique(File(folder, r.meta.name))
                tmp = File(target.path + ".part")
                tmp!!.outputStream().use { out ->
                    val buf = ByteArray(1 shl 18)
                    var pos = 0L
                    while (pos < r.size) {
                        val n = r.read(pos, buf, 0, buf.size)
                        if (n <= 0) throw IOException("the private file is incomplete")
                        out.write(buf, 0, n)
                        pos += n
                        onProgress(pos.toFloat() / r.size)
                    }
                    out.fd.sync()
                }
                if (!tmp!!.renameTo(target)) throw IOException("the file couldn't be saved")
                rescan(target.path)
            }
            file.delete()
            null
        } catch (e: Exception) { tmp?.delete(); "Couldn't unlock ${m.name}: ${e.message}" }
    }

    fun delete(m: Media) = if (File(m.path).delete()) null else "Couldn't delete ${m.name}."

    private fun rescan(p: String) = MediaScannerConnection.scanFile(context, arrayOf(p), null) { _, _ -> library.refresh() }

    fun thumbnail(m: Media): Bitmap? = open(m.uri).use { r ->
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(object : MediaDataSource() {
                override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int) = r.read(position, buffer, offset, size)
                override fun getSize() = r.size
                override fun close() = Unit
            })
            val at = m.duration * 1000 / 10
            if (android.os.Build.VERSION.SDK_INT >= 27) mmr.getScaledFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 200) else mmr.getFrameAtTime(at)
        } finally { mmr.release() }
    }

    /** A seekable descriptor that decrypts on the fly, for the VLC engine. Nothing decrypted touches storage. */
    fun openDescriptor(uri: Uri): ParcelFileDescriptor {
        val r = open(uri)
        val thread = HandlerThread("vault-read").apply { start() }
        return context.getSystemService(StorageManager::class.java).openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, object : ProxyFileDescriptorCallback() {
            override fun onGetSize() = r.size
            override fun onRead(offset: Long, size: Int, data: ByteArray): Int = try {
                var n = 0
                while (n < size) { val k = r.read(offset + n, data, n, size - n); if (k <= 0) break; n += k }
                n
            } catch (_: IOException) { throw ErrnoException("read", OsConstants.EIO) }
            override fun onRelease() { r.close(); thread.quitSafely() }
        }, Handler(thread.looper))
    }

    companion object { const val DIR = ".MyPlayerVault" }
}
