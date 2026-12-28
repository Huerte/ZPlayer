// ZPlayer, https://github.com/Huerte/ZPlayer
// Copyright (C) 2026 Huerte. SPDX-License-Identifier: GPL-3.0-or-later

package app.myplayer.data

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class VaultMeta(val name: String, val original: String, val duration: Long, val added: Long)

/**
 * Encrypted file format, free of Android classes so it can be unit tested.
 *
 * A 4096 byte header (magic, salt, IV, AES-GCM sealed details) is followed by the content in AES-256-CTR,
 * which can be decrypted from any offset, so seeking is as fast as in a normal file.
 */
object VaultFile {
    const val HEADER = 4096L
    private val MAGIC = "MPV1".toByteArray()
    private val random = SecureRandom()

    fun randomBytes(n: Int) = ByteArray(n).also(random::nextBytes)

    /** Each file has its own keys, derived from the master key and the file's salt. */
    private fun key(master: ByteArray, salt: ByteArray, use: String) = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(master, "HmacSHA256"))
        update(salt)
        SecretKeySpec(doFinal(use.toByteArray()), "AES")
    }

    fun gcm(mode: Int, key: SecretKeySpec, iv: ByteArray, data: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run { init(mode, key, GCMParameterSpec(128, iv)); doFinal(data) }

    fun pbkdf2(secret: String, salt: ByteArray, rounds: Int = 120_000): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(secret.toCharArray(), salt, rounds, 256)).encoded

    /**
     * Encrypts [input] to [target] and reads it back to prove the copy is good before returning.
     * The caller may delete the original only after this returns normally.
     */
    fun encrypt(master: ByteArray, input: InputStream, target: File, meta: VaultMeta, onBytes: (Long) -> Unit = {}) {
        val salt = randomBytes(16)
        val iv = randomBytes(16)
        val tmp = File(target.path + ".part")
        val plainHash = MessageDigest.getInstance("SHA-256")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(header(master, salt, iv, meta))
                val c = ctr(key(master, salt, "data"), iv, 0)
                val buf = ByteArray(1 shl 18)
                var done = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    plainHash.update(buf, 0, n)
                    c.update(buf, 0, n)?.let(out::write)
                    done += n
                    onBytes(done)
                }
                out.flush()
                out.fd.sync()
            }
            val check = MessageDigest.getInstance("SHA-256")
            Reader(tmp, master).use { r ->
                val buf = ByteArray(1 shl 18)
                var pos = 0L
                while (true) { val n = r.read(pos, buf, 0, buf.size); if (n <= 0) break; check.update(buf, 0, n); pos += n }
            }
            if (!check.digest().contentEquals(plainHash.digest())) throw IOException("Verification failed")
            if (!tmp.renameTo(target)) throw IOException("Couldn't save the private copy")
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
    }

    private fun header(master: ByteArray, salt: ByteArray, iv: ByteArray, m: VaultMeta): ByteArray {
        val plain = ByteArrayOutputStream().also { b ->
            DataOutputStream(b).run { writeUTF(m.name); writeUTF(m.original); writeLong(m.duration); writeLong(m.added) }
        }.toByteArray()
        val sealed = gcm(Cipher.ENCRYPT_MODE, key(master, salt, "meta"), iv.copyOf(12), plain)
        return ByteArrayOutputStream().also { b ->
            DataOutputStream(b).run { write(MAGIC); write(salt); write(iv); writeInt(sealed.size); write(sealed) }
        }.toByteArray().also { require(it.size <= HEADER) { "File name too long" } }.copyOf(HEADER.toInt())
    }

    private fun ctr(key: SecretKeySpec, iv: ByteArray, block: Long): Cipher {
        val sum = BigInteger(1, iv).add(BigInteger.valueOf(block)).toByteArray()
        val counter = ByteArray(16)
        for (i in 0 until minOf(16, sum.size)) counter[15 - i] = sum[sum.size - 1 - i]
        return Cipher.getInstance("AES/CTR/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, IvParameterSpec(counter)) }
    }

    /** Random access to the decrypted content. Safe to call from several threads. */
    class Reader(file: File, master: ByteArray) : Closeable {
        private val raf = RandomAccessFile(file, "r")
        private val key: SecretKeySpec
        private val iv: ByteArray
        val meta: VaultMeta
        val size: Long
        private var cipher: Cipher? = null
        private var next = -1L

        init {
            try {
                val head = ByteArray(HEADER.toInt()).also(raf::readFully)
                val d = DataInputStream(ByteArrayInputStream(head))
                if (!ByteArray(4).also(d::readFully).contentEquals(MAGIC)) throw IOException("Not a private file")
                val salt = ByteArray(16).also(d::readFully)
                iv = ByteArray(16).also(d::readFully)
                val n = d.readInt()
                if (n !in 1..4056) throw IOException("Damaged private file")
                val plain = gcm(Cipher.DECRYPT_MODE, key(master, salt, "meta"), iv.copyOf(12), ByteArray(n).also(d::readFully))
                meta = DataInputStream(ByteArrayInputStream(plain)).run { VaultMeta(readUTF(), readUTF(), readLong(), readLong()) }
                key = key(master, salt, "data")
                size = raf.length() - HEADER
            } catch (e: Throwable) {
                raf.close()
                throw e
            }
        }

        @Synchronized
        fun read(pos: Long, buf: ByteArray, off: Int, len: Int): Int {
            if (pos >= size) return -1
            if (len == 0) return 0
            if (pos != next || cipher == null) {
                cipher = ctr(key, iv, pos / 16)
                val skip = (pos % 16).toInt()
                if (skip > 0) cipher!!.update(ByteArray(skip))
                raf.seek(HEADER + pos)
            }
            val n = raf.read(buf, off, minOf(len.toLong(), size - pos).toInt())
            if (n <= 0) { next = -1; return -1 }
            val got = cipher!!.update(buf, off, n, buf, off)
            check(got == n)
            next = pos + n
            return n
        }

        override fun close() = raf.close()
    }
}
