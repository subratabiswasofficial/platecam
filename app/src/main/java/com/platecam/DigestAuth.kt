package com.platecam

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** HTTP Digest login (RFC 7616, MD5 with qop=auth, the variant every client supports). */
class DigestAuth(
    private val user: String,
    pass: String,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    enum class Result { OK, STALE, DENIED }

    private val ha1 = md5("$user:$REALM:$pass")
    private val key = SecretKeySpec(ByteArray(32).also { SecureRandom().nextBytes(it) }, "HmacSHA256")

    /** Request counters already used, so a sniffed login can't be replayed. */
    private val used = object : LinkedHashMap<String, Unit>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?) = size > 5_000
    }

    fun challenge(stale: Boolean) =
        "Digest realm=\"$REALM\", qop=\"auth\", algorithm=MD5, nonce=\"${sign(clock())}\"" + if (stale) ", stale=true" else ""

    fun check(method: String, target: String, header: String?): Result {
        if (header == null || !header.startsWith("Digest ", ignoreCase = true)) return Result.DENIED
        val p = parse(header.substring(7))
        val nonce = p["nonce"] ?: return Result.DENIED
        val nc = p["nc"] ?: return Result.DENIED
        val cnonce = p["cnonce"] ?: return Result.DENIED
        val response = p["response"] ?: return Result.DENIED
        if (p["qop"] != "auth" || p["uri"] != target || p["realm"] != REALM) return Result.DENIED
        if (p["algorithm"]?.equals("MD5", ignoreCase = true) == false) return Result.DENIED

        val expected = md5("$ha1:$nonce:$nc:$cnonce:auth:${md5("$method:$target")}")
        val passOk = MessageDigest.isEqual(expected.toByteArray(), response.lowercase().toByteArray())
        val userOk = MessageDigest.isEqual(user.toByteArray(), p["username"].orEmpty().toByteArray())
        if (!passOk || !userOk) return Result.DENIED

        val issued = nonce.substringBefore('-').toLongOrNull(16) ?: return Result.STALE
        if (!MessageDigest.isEqual(sign(issued).toByteArray(), nonce.toByteArray())) return Result.STALE
        if (clock() - issued > NONCE_LIFE_MS) return Result.STALE
        val fresh = synchronized(used) { used.put("$nonce:$nc:$cnonce", Unit) == null }
        return if (fresh) Result.OK else Result.STALE
    }

    private fun sign(time: Long): String {
        val mac = Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal(time.toString().toByteArray())
        return time.toString(16) + "-" + hex(mac.copyOf(16))
    }

    private fun parse(s: String): Map<String, String> =
        PARAM.findAll(s).associate { m ->
            val quoted = m.groups[2]?.value
            m.groupValues[1].lowercase() to (quoted?.replace("\\\"", "\"") ?: m.groupValues[3])
        }

    companion object {
        const val REALM = "PlateCam"
        private const val NONCE_LIFE_MS = 10 * 60_000L
        private val PARAM = Regex("""([A-Za-z0-9]+)\s*=\s*(?:"((?:[^"\\]|\\.)*)"|([^\s,"]+))""")

        private fun md5(s: String) = hex(MessageDigest.getInstance("MD5").digest(s.toByteArray()))
        private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    }
}
