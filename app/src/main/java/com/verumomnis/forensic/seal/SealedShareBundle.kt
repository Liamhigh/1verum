package com.verumomnis.forensic.seal

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneId
import java.util.zip.CRC32
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * One shareable ZIP for a sealed document, matching the website bundle
 * (seal-share-bundle.js): sealed PDF, shareable seal certificate, .ots receipt,
 * anchor certificate, and README.txt. The Private Certificate is never included.
 *
 * The ZIP is only a container. [SealedExportGateway] checks every entry before
 * the archive is staged for sharing.
 */
object SealedShareBundle {
    private val PRIVATE_CERT_NAME = Regex("-seal-certificate-private-do-not-share\\.pdf$", RegexOption.IGNORE_CASE)

    data class Entry(val name: String, val bytes: ByteArray)

    fun isPrivateCertificate(name: String): Boolean = PRIVATE_CERT_NAME.containsMatchIn(name)

    fun bundleName(sealId: String): String {
        val id = sealId.replace(Regex("[^A-Za-z0-9._-]+"), "_").ifBlank { "verum-omnis" }
        return "$id-sealed-bundle.zip"
    }

    fun collect(sealId: String, files: List<Pair<String, File>>, passwordProtectedZip: Boolean): List<Entry> {
        val entries = mutableListOf<Entry>()
        val used = mutableSetOf<String>()
        val privateBytes = files.filter { isPrivateCertificate(it.second.name) || isPrivateCertificate(it.first) }
            .mapNotNull { runCatching { it.second.readBytes() }.getOrNull() }
        for ((_, file) in files) {
            if (!file.isFile || file.length() <= 0L) continue
            if (isPrivateCertificate(file.name)) continue
            val bytes = runCatching { file.readBytes() }.getOrNull() ?: continue
            if (privateBytes.any { it.contentEquals(bytes) }) continue
            var name = file.name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_")
            var n = 2
            val dot = name.lastIndexOf('.')
            while (name.lowercase() in used) {
                name = if (dot > 0) file.name.substring(0, dot) + " ($n)" + file.name.substring(dot) else file.name + " ($n)"
                n++
            }
            used += name.lowercase()
            entries += Entry(name, bytes)
        }
        if (entries.isEmpty()) return emptyList()
        val names = entries.map { it.name }
        val readme = readme(sealId, names, passwordProtectedZip)
        entries += Entry("README.txt", readme.toByteArray(Charsets.UTF_8))
        return entries
    }

    fun readme(sealId: String, names: List<String>, passwordProtected: Boolean): String {
        val lines = mutableListOf<String>()
        lines += "VERUM OMNIS - SEALED BUNDLE"
        lines += "Seal ID: $sealId"
        lines += ""
        lines += "This ZIP holds the sealed document and the files that go with it:"
        names.forEach { lines += "  - $it" }
        lines += "  - README.txt (this file)"
        lines += ""
        if (passwordProtected) {
            lines += "PASSWORD"
            lines += "This ZIP is encrypted with AES-256. The sender chose the password when sealing"
            lines += "and sends it to you separately, never in the same message as this ZIP."
            lines += "If your phone's file app cannot open an AES-encrypted ZIP, use 7-Zip, ZArchiver"
            lines += "or WinZip."
            lines += ""
        }
        lines += "HOW TO VERIFY"
        lines += "1. Unzip this bundle" + (if (passwordProtected) " with the password" else "") + "."
        lines += "2. Open https://verumglobal.foundation/verify.html in any browser. No account is needed."
        lines += "3. Load the sealed document in the Verification Hub."
        lines += "4. The Hub recomputes the file fingerprint and compares it with the embedded seal"
        lines += "   record. Verification of the document happens on the website."
        if (names.any { it.endsWith(".ots", ignoreCase = true) }) {
            lines += "5. After loading the document, use \"Upload the .ots receipt\" and select the included .ots receipt."
            lines += "   Always send the document and its .ots receipt together."
        } else {
            lines += "5. No detached .ots receipt is included in this bundle."
        }
        lines += ""
        lines += "You can also check an .ots receipt at opentimestamps.org and look up the Bitcoin block at mempool.space."
        lines += ""
        lines += "Seals prove integrity and time of sealing only."
        lines += ""
        lines += "The private certificate stays with the sender and is not included in this bundle."
        lines += ""
        return lines.joinToString("\r\n")
    }

    fun build(entries: List<Entry>, password: String?, modifiedAtMs: Long = System.currentTimeMillis()): ByteArray =
        ByteArrayOutputStream().also { write(entries, password, it, modifiedAtMs) }.toByteArray()

    /** Writes the ZIP as it goes, so that a large bundle is not held in memory a second time. */
    fun write(entries: List<Entry>, password: String?, out: OutputStream, modifiedAtMs: Long = System.currentTimeMillis()) {
        require(entries.isNotEmpty())
        val counted = CountingOutput(out)
        if (password.isNullOrEmpty()) plainZip(entries, modifiedAtMs, counted) else aesZip(entries, password, modifiedAtMs, counted)
        counted.flush()
    }

    private class CountingOutput(private val out: OutputStream) : OutputStream() {
        var size = 0L
            private set
        override fun write(b: Int) { out.write(b); size++ }
        override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); size += len }
        override fun flush() = out.flush()
    }

    private fun dos(ms: Long): Pair<Int, Int> {
        val z = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
        val year = z.year.coerceIn(1980, 2107)
        val time = (z.hour shl 11) or (z.minute shl 5) or (z.second / 2)
        val date = ((year - 1980) shl 9) or (z.monthValue shl 5) or z.dayOfMonth
        return time to date
    }

    private fun extraTime(ms: Long): ByteArray {
        val x = ByteArray(9)
        x[0] = 0x55; x[1] = 0x54
        x[2] = 5; x[3] = 0
        x[4] = 1
        val sec = (ms / 1000).toInt()
        x[5] = sec.toByte(); x[6] = (sec ushr 8).toByte(); x[7] = (sec ushr 16).toByte(); x[8] = (sec ushr 24).toByte()
        return x
    }

    private fun le16(out: OutputStream, v: Int) { out.write(v and 0xff); out.write((v ushr 8) and 0xff) }
    private fun le32(out: OutputStream, v: Long) {
        out.write((v and 0xff).toInt()); out.write(((v ushr 8) and 0xff).toInt())
        out.write(((v ushr 16) and 0xff).toInt()); out.write(((v ushr 24) and 0xff).toInt())
    }

    private fun plainZip(entries: List<Entry>, ms: Long, locals: CountingOutput) {
        val (time, date) = dos(ms)
        val xt = extraTime(ms)
        val central = ByteArrayOutputStream()
        for (e in entries) {
            val name = e.name.toByteArray(Charsets.UTF_8)
            val crc = CRC32().apply { update(e.bytes) }.value
            val offset = locals.size
            le32(locals, 0x04034b50); le16(locals, 20); le16(locals, 0x0800); le16(locals, 0)
            le16(locals, time); le16(locals, date); le32(locals, crc)
            le32(locals, e.bytes.size.toLong()); le32(locals, e.bytes.size.toLong())
            le16(locals, name.size); le16(locals, xt.size)
            locals.write(name); locals.write(xt); locals.write(e.bytes)

            le32(central, 0x02014b50); le16(central, 20); le16(central, 20); le16(central, 0x0800); le16(central, 0)
            le16(central, time); le16(central, date); le32(central, crc)
            le32(central, e.bytes.size.toLong()); le32(central, e.bytes.size.toLong())
            le16(central, name.size); le16(central, xt.size); le16(central, 0)
            le16(central, 0); le16(central, 0); le32(central, 0); le32(central, offset)
            central.write(name); central.write(xt)
        }
        val cd = central.toByteArray()
        val offset = locals.size
        locals.write(cd)
        le32(locals, 0x06054b50); le16(locals, 0); le16(locals, 0)
        le16(locals, entries.size); le16(locals, entries.size)
        le32(locals, cd.size.toLong()); le32(locals, offset); le16(locals, 0)
    }

    /** WinZip AES-256, AE-2, stored entries. */
    private fun aesZip(entries: List<Entry>, password: String, ms: Long, locals: CountingOutput) {
        val (time, date) = dos(ms)
        val xt = extraTime(ms)
        val aesExtra = byteArrayOf(
            0x01, 0x99.toByte(), 7, 0,
            2, 0,
            'A'.code.toByte(), 'E'.code.toByte(),
            3,
            0, 0
        )
        val extra = aesExtra + xt
        val central = ByteArrayOutputStream()
        val random = SecureRandom()
        for (e in entries) {
            val name = e.name.toByteArray(Charsets.UTF_8)
            val salt = ByteArray(16).also { random.nextBytes(it) }
            val derived = pbkdf2(password, salt)
            val encKey = derived.copyOfRange(0, 32)
            val macKey = derived.copyOfRange(32, 64)
            val verify = derived.copyOfRange(64, 66)
            val cipherText = aesCtr(encKey, e.bytes)
            val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(macKey, "HmacSHA1")) }.doFinal(cipherText)
            val payload = salt + verify + cipherText + mac.copyOf(10)
            val offset = locals.size
            le32(locals, 0x04034b50); le16(locals, 51); le16(locals, 0x0801); le16(locals, 99)
            le16(locals, time); le16(locals, date); le32(locals, 0)
            le32(locals, payload.size.toLong()); le32(locals, e.bytes.size.toLong())
            le16(locals, name.size); le16(locals, extra.size)
            locals.write(name); locals.write(extra); locals.write(payload)

            le32(central, 0x02014b50); le16(central, 51); le16(central, 51); le16(central, 0x0801); le16(central, 99)
            le16(central, time); le16(central, date); le32(central, 0)
            le32(central, payload.size.toLong()); le32(central, e.bytes.size.toLong())
            le16(central, name.size); le16(central, extra.size); le16(central, 0)
            le16(central, 0); le16(central, 0); le32(central, 0); le32(central, offset)
            central.write(name); central.write(extra)
        }
        val cd = central.toByteArray()
        val offset = locals.size
        locals.write(cd)
        le32(locals, 0x06054b50); le16(locals, 0); le16(locals, 0)
        le16(locals, entries.size); le16(locals, entries.size)
        le32(locals, cd.size.toLong()); le32(locals, offset); le16(locals, 0)
    }

    private fun pbkdf2(password: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, 1000, 66 * 8)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).encoded
    }

    /** WinZip AES uses CTR with a little-endian counter starting at 1. */
    private fun aesCtr(key: ByteArray, data: ByteArray): ByteArray {
        val aes = Cipher.getInstance("AES/ECB/NoPadding")
        aes.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        val out = ByteArray(data.size)
        val counter = ByteArray(16)
        var block = 1L
        var offset = 0
        while (offset < data.size) {
            var v = block
            for (i in 0 until 16) { counter[i] = (v and 0xff).toByte(); v = v ushr 8 }
            val stream = aes.doFinal(counter)
            val n = minOf(16, data.size - offset)
            for (i in 0 until n) out[offset + i] = (data[offset + i].toInt() xor stream[i].toInt()).toByte()
            offset += n
            block++
        }
        return out
    }
}
