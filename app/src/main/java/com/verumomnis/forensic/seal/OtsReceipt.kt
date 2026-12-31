package com.verumomnis.forensic.seal

import java.security.MessageDigest

/**
 * Detached OpenTimestamps (.ots) receipt reader, upgrader and Bitcoin block check.
 * Ported from the website's ots-proof.js so Android reads, upgrades and checks
 * receipts the same way the website does.
 *
 * This reports timestamp facts only (the digest a receipt commits to, whether a
 * calendar is still pending, which Bitcoin block attests it and whether that
 * block really carries it). It never judges a document; verification of a sealed
 * file stays on the website.
 */
object OtsReceipt {

    private val MAGIC = hex("004f70656e54696d657374616d7073000050726f6f6600bf89e2e884e89294")
    private val TAG_PENDING = hex("83dfe30d2ef90c8e")
    private val TAG_BITCOIN = hex("0588960d73d71901")

    private const val OP_SHA1 = 0x02
    private const val OP_RIPEMD160 = 0x03
    private const val OP_SHA256 = 0x08
    private const val OP_KECCAK256 = 0x67
    private const val OP_APPEND = 0xf0
    private const val OP_PREPEND = 0xf1
    private const val OP_REVERSE = 0xf2
    private const val OP_HEXLIFY = 0xf3

    val DEFAULT_CALENDARS = listOf(
        "https://alice.btc.calendar.opentimestamps.org",
        "https://bob.btc.calendar.opentimestamps.org",
        "https://a.pool.opentimestamps.org",
        "https://b.pool.opentimestamps.org",
        "https://a.pool.eternitywall.com"
    )

    class Attestation(val tag: ByteArray, val payload: ByteArray)

    class Node(val message: ByteArray) {
        val attestations = mutableListOf<Attestation>()
        val ops = mutableListOf<Op>()
    }

    class Op(val op: Int, val arg: ByteArray?, val child: Node)

    class Parsed(val digest: ByteArray, val root: Node, val headerLength: Int)

    data class Pending(val uri: String, val commitmentHex: String)

    data class Summary(
        val valid: Boolean,
        val error: String? = null,
        /** SHA-256 the receipt commits to, hex. */
        val digestHex: String = "",
        val pending: List<Pending> = emptyList(),
        /** Bitcoin block heights attested in the receipt. */
        val bitcoinHeights: List<Long> = emptyList()
    ) {
        val hasBitcoin: Boolean get() = bitcoinHeights.isNotEmpty()
    }

    private class Reader(val bytes: ByteArray, var pos: Int) {
        fun read(n: Int): ByteArray {
            if (n < 0 || pos + n > bytes.size) throw IllegalArgumentException("truncated proof")
            val out = bytes.copyOfRange(pos, pos + n)
            pos += n
            return out
        }
        fun varuint(): Long {
            var value = 0L
            var factor = 1L
            var count = 0
            while (true) {
                val b = read(1)[0].toInt() and 0xff
                value += (b and 0x7f).toLong() * factor
                if (++count > 8) throw IllegalArgumentException("invalid varuint")
                if (b and 0x80 == 0) break
                factor *= 128
            }
            return value
        }
        fun varbytes(max: Int): ByteArray {
            val len = varuint()
            if (len > max) throw IllegalArgumentException("oversized field")
            return read(len.toInt())
        }
    }

    private fun digestOf(algorithm: String, data: ByteArray) = MessageDigest.getInstance(algorithm).digest(data)

    private fun apply(op: Int, arg: ByteArray?, msg: ByteArray): ByteArray = when (op) {
        OP_APPEND -> msg + (arg ?: ByteArray(0))
        OP_PREPEND -> (arg ?: ByteArray(0)) + msg
        OP_REVERSE -> msg.reversedArray()
        OP_HEXLIFY -> toHex(msg).toByteArray(Charsets.US_ASCII)
        OP_SHA256 -> digestOf("SHA-256", msg)
        OP_SHA1 -> digestOf("SHA-1", msg)
        OP_RIPEMD160 -> digestOf("RIPEMD160", msg)
        else -> throw IllegalArgumentException("unsupported proof operation 0x" + op.toString(16))
    }

    private fun parseNode(r: Reader, msg: ByteArray, depth: Int, counter: IntArray): Node {
        if (depth > 256) throw IllegalArgumentException("proof too deep")
        val n = Node(msg)
        var more: Boolean
        do {
            if (++counter[0] > 4096) throw IllegalArgumentException("too many operations")
            var tag = r.read(1)[0].toInt() and 0xff
            more = tag == 0xff
            if (more) tag = r.read(1)[0].toInt() and 0xff
            if (tag == 0x00) {
                val attTag = r.read(8)
                val payload = r.varbytes(8192)
                n.attestations += Attestation(attTag, payload)
            } else {
                var arg: ByteArray? = null
                if (tag == OP_APPEND || tag == OP_PREPEND) {
                    arg = r.varbytes(4096)
                    if (msg.size + arg.size > 8192) throw IllegalArgumentException("oversized message")
                } else if (tag == OP_KECCAK256) {
                    throw IllegalArgumentException("unsupported proof operation 0x67")
                }
                val next = apply(tag, arg, msg)
                n.ops += Op(tag, arg, parseNode(r, next, depth + 1, counter))
            }
        } while (more)
        return n
    }

    /** Parse a full detached .ots file. Throws IllegalArgumentException when malformed. */
    fun parse(bytes: ByteArray): Parsed {
        if (bytes.size > 1_048_576) throw IllegalArgumentException("receipt is larger than 1 MB")
        val r = Reader(bytes, 0)
        if (!r.read(MAGIC.size).contentEquals(MAGIC)) throw IllegalArgumentException("not an OpenTimestamps proof file")
        val version = r.varuint()
        if (version != 1L) throw IllegalArgumentException("unsupported receipt version " + version)
        val op = r.read(1)[0].toInt() and 0xff
        val len = when (op) {
            OP_SHA256 -> 32
            OP_SHA1, OP_RIPEMD160 -> 20
            else -> throw IllegalArgumentException("unsupported file hash op 0x" + op.toString(16))
        }
        val digest = r.read(len)
        val headerLength = r.pos
        val root = parseNode(r, digest, 0, intArrayOf(0))
        if (r.pos != bytes.size) throw IllegalArgumentException("trailing bytes after timestamp")
        return Parsed(digest, root, headerLength)
    }

    private fun pendingUri(payload: ByteArray): String? = runCatching {
        val pr = Reader(payload, 0)
        val uri = pr.varbytes(8192)
        if (pr.pos != payload.size) null else String(uri, Charsets.UTF_8)
    }.getOrNull()

    private fun payloadVaruint(payload: ByteArray): Long? = runCatching {
        val pr = Reader(payload, 0)
        val v = pr.varuint()
        if (pr.pos != payload.size) null else v
    }.getOrNull()

    fun summary(bytes: ByteArray): Summary {
        val p = try {
            parse(bytes)
        } catch (e: Exception) {
            return Summary(valid = false, error = e.message ?: "unreadable receipt")
        }
        val pending = mutableListOf<Pending>()
        val heights = mutableListOf<Long>()
        fun walk(n: Node) {
            for (a in n.attestations) {
                if (a.tag.contentEquals(TAG_PENDING)) {
                    pendingUri(a.payload)?.let { pending += Pending(it, toHex(n.message)) }
                } else if (a.tag.contentEquals(TAG_BITCOIN)) {
                    payloadVaruint(a.payload)?.let { heights += it }
                }
            }
            n.ops.forEach { walk(it.child) }
        }
        walk(p.root)
        return Summary(true, null, toHex(p.digest), pending, heights.distinct())
    }

    private fun serializeNode(n: Node, out: java.io.ByteArrayOutputStream) {
        val total = n.attestations.size + n.ops.size
        if (total == 0) throw IllegalArgumentException("empty timestamp node")
        var k = 0
        fun sep() { k++; if (k < total) out.write(0xff) }
        for (a in n.attestations) {
            sep()
            out.write(0x00)
            out.write(a.tag)
            writeVarbytes(out, a.payload)
        }
        for (o in n.ops) {
            sep()
            out.write(o.op)
            if (o.arg != null) writeVarbytes(out, o.arg)
            serializeNode(o.child, out)
        }
    }

    private fun writeVaruint(out: java.io.ByteArrayOutputStream, v: Int) {
        var value = v
        while (true) {
            val b = value and 0x7f
            value = value ushr 7
            if (value == 0) { out.write(b); return }
            out.write(b or 0x80)
        }
    }

    private fun writeVarbytes(out: java.io.ByteArrayOutputStream, b: ByteArray) {
        writeVaruint(out, b.size)
        out.write(b)
    }

    fun serialize(p: Parsed, original: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(original, 0, p.headerLength)
        serializeNode(p.root, out)
        return out.toByteArray()
    }

    private fun merge(into: Node, from: Node) {
        for (a in from.attestations) {
            if (into.attestations.none { it.tag.contentEquals(a.tag) && it.payload.contentEquals(a.payload) }) {
                into.attestations += a
            }
        }
        for (o in from.ops) {
            val match = into.ops.firstOrNull {
                it.op == o.op && ((it.arg == null && o.arg == null) ||
                    (it.arg != null && o.arg != null && it.arg.contentEquals(o.arg)))
            }
            if (match != null) merge(match.child, o.child) else into.ops += o
        }
    }

    enum class UpgradeStatus { CONFIRMED, PENDING, OFFLINE, INVALID }

    data class UpgradeResult(val status: UpgradeStatus, val bytes: ByteArray, val message: String)

    /** GET <calendar>/timestamp/<commitment>. Returns body, or null with reached=true on 404. */
    fun interface CalendarFetcher {
        /** Pair(http status or -1 on network failure, body). */
        fun get(url: String): Pair<Int, ByteArray?>
    }

    fun normalizeCalendar(url: String): String? {
        var u = url.trim()
        while (u.endsWith("/")) u = u.dropLast(1)
        if (u.endsWith("/digest")) u = u.dropLast(7)
        if (!u.startsWith("https://")) return null
        return u
    }

    /**
     * Upgrade a receipt the way the reference client and the website do: replay the
     * operations to each pending attestation, ask that calendar for the commitment
     * reached there, and graft the answer onto the receipt at that node.
     */
    fun upgrade(bytes: ByteArray, fetcher: CalendarFetcher, extraCalendars: List<String> = DEFAULT_CALENDARS): UpgradeResult {
        val parsed = try {
            parse(bytes)
        } catch (e: Exception) {
            return UpgradeResult(UpgradeStatus.INVALID, bytes, e.message ?: "unreadable receipt")
        }
        if (summary(bytes).hasBitcoin) {
            return UpgradeResult(UpgradeStatus.CONFIRMED, bytes, "The receipt already carries a Bitcoin attestation.")
        }
        data class Ask(val node: Node, val url: String)
        val asks = mutableListOf<Ask>()
        fun addAsk(node: Node, url: String) {
            val u = normalizeCalendar(url) ?: return
            if (asks.none { it.url == u && it.node === node }) asks += Ask(node, u)
        }
        fun collect(n: Node) {
            for (a in n.attestations) {
                if (a.tag.contentEquals(TAG_PENDING)) pendingUri(a.payload)?.let { addAsk(n, it) }
            }
            n.ops.forEach { collect(it.child) }
        }
        collect(parsed.root)
        if (asks.isEmpty()) extraCalendars.forEach { addAsk(parsed.root, it) }
        if (asks.isEmpty()) return UpgradeResult(UpgradeStatus.OFFLINE, bytes, "The receipt names no calendar to ask.")

        var reached = false
        var changed = false
        var lastError: String? = null
        for (ask in asks) {
            val (code, body) = runCatching { fetcher.get(ask.url + "/timestamp/" + toHex(ask.node.message)) }
                .getOrElse { -1 to null }
            when {
                code == -1 -> lastError = "Could not reach " + ask.url
                code == 404 -> reached = true
                code !in 200..299 -> { lastError = "HTTP " + code + " from " + ask.url }
                body == null || body.isEmpty() || body.size > 65536 -> { reached = true; lastError = "Unusable answer from " + ask.url }
                else -> {
                    reached = true
                    runCatching {
                        val fr = Reader(body, 0)
                        val frag = parseNode(fr, ask.node.message, 0, intArrayOf(0))
                        if (fr.pos != body.size) throw IllegalArgumentException("trailing bytes in calendar answer")
                        merge(ask.node, frag)
                        changed = true
                    }.onFailure { lastError = it.message }
                }
            }
        }
        val out = if (changed) serialize(parsed, bytes) else bytes
        val s = summary(out)
        return when {
            s.valid && s.hasBitcoin -> UpgradeResult(UpgradeStatus.CONFIRMED, out, "The calendar returned a Bitcoin attestation.")
            reached -> UpgradeResult(UpgradeStatus.PENDING, out, "The calendar has not anchored this receipt in Bitcoin yet.")
            else -> UpgradeResult(UpgradeStatus.OFFLINE, bytes, lastError ?: "No calendar could be reached.")
        }
    }

    enum class ChainStatus { CONFIRMED, MISMATCH, UNAVAILABLE, NO_ATTESTATION }

    data class ChainResult(
        val status: ChainStatus,
        val height: Long? = null,
        /** Block time in epoch seconds, only when both explorers agree. */
        val blockTime: Long? = null,
        val message: String = ""
    )

    fun interface HttpGetter {
        /** Body as text, or null. */
        fun get(url: String): String?
    }

    /** Merkle roots (hex, display order) committed by Bitcoin attestations at [height], replaying the path. */
    private fun rootsAt(p: Parsed, height: Long): List<String> {
        val roots = mutableListOf<String>()
        fun walk(n: Node) {
            for (a in n.attestations) {
                if (a.tag.contentEquals(TAG_BITCOIN) && payloadVaruint(a.payload) == height && n.message.size == 32) {
                    roots += toHex(n.message.reversedArray())
                }
            }
            n.ops.forEach { walk(it.child) }
        }
        walk(p.root)
        return roots
    }

    /**
     * Check that the attested block is on the Bitcoin chain and carries the receipt's
     * merkle root, requiring mempool.space and blockstream.info to agree, as the website does.
     */
    fun checkChain(bytes: ByteArray, http: HttpGetter): ChainResult {
        val p = try { parse(bytes) } catch (e: Exception) {
            return ChainResult(ChainStatus.NO_ATTESTATION, message = e.message ?: "unreadable receipt")
        }
        val heights = summary(bytes).bitcoinHeights
        if (heights.isEmpty()) return ChainResult(ChainStatus.NO_ATTESTATION, message = "The receipt has no Bitcoin attestation yet.")
        var last: ChainResult? = null
        for (h in heights) {
            val roots = rootsAt(p, h)
            if (roots.isEmpty()) continue
            data class Block(val hash: String, val root: String, val time: Long?)
            fun explorer(base: String): Block? = runCatching {
                val hash = http.get(base + "/block-height/" + h)?.trim()?.lowercase() ?: return null
                if (!Regex("^[0-9a-f]{64}$").matches(hash)) return null
                val json = http.get(base + "/block/" + hash) ?: return null
                val root = Regex("\"merkle_root\"\\s*:\\s*\"([0-9a-fA-F]{64})\"").find(json)?.groupValues?.get(1)?.lowercase() ?: return null
                val time = Regex("\"timestamp\"\\s*:\\s*(\\d+)").find(json)?.groupValues?.get(1)?.toLongOrNull()
                Block(hash, root, time)
            }.getOrNull()
            val a = explorer("https://mempool.space/api")
            val b = explorer("https://blockstream.info/api")
            if (a == null || b == null) {
                last = ChainResult(ChainStatus.UNAVAILABLE, h, message = "The block explorers could not be reached.")
                continue
            }
            if (a.hash != b.hash || a.root != b.root) {
                last = ChainResult(ChainStatus.UNAVAILABLE, h, message = "The block explorers disagree.")
                continue
            }
            if (roots.none { it == a.root }) {
                last = ChainResult(ChainStatus.MISMATCH, h, message = "Block " + h + " does not carry this receipt's merkle root.")
                continue
            }
            val time = if (a.time != null && a.time == b.time) a.time else null
            return ChainResult(ChainStatus.CONFIRMED, h, time, "Bitcoin block " + h + " carries this receipt's merkle root.")
        }
        return last ?: ChainResult(ChainStatus.NO_ATTESTATION, message = "No valid Bitcoin path in the receipt.")
    }

    fun toHex(b: ByteArray): String = b.joinToString("") { "%02x".format(it.toInt() and 0xff) }

    fun hex(s: String): ByteArray = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
