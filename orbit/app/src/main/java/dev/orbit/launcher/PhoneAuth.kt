package dev.orbit.launcher

import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Who may use the phone remote. No Android code in here, so it is tested on the PC.
 *
 *  - The 6-digit code works only while the pairing screen is open on the TV. It is new every time,
 *    lasts [CODE_MS], works once, and [MAX_WRONG] wrong tries end it until the screen is opened again.
 *  - Pairing gives each phone its own 256-bit token. The TV keeps only a hash of it.
 *  - Wrong codes and wrong tokens never affect phones that are already paired.
 *  - The TV proves to a phone that it knows it ([proof]) before the phone sends its token.
 */
class PhoneAuth(
    private val read: () -> String?,
    private val write: (String) -> Unit,
    private val now: () -> Long,                                  // for time limits; never jumps
    private val date: () -> Long = System::currentTimeMillis,     // shown to the user
    private val random: SecureRandom = SecureRandom(),
) {
    class Phone(
        val id: String,
        val name: String,
        val pairedAt: Long,
        internal val hash: String,
        internal val proofKey: String,
        internal val via: String,   // id of the browser that opened the app and passed the pairing on, or ""
    )

    sealed class Result {
        class Paired(val phone: Phone, val token: String) : Result()
        object Wrong : Result()
        object Closed : Result()    // the pairing screen is not open (or the code ran out)
        object Locked : Result()    // too many wrong tries on this pairing screen
        object Full : Result()
    }

    private class Window(var code: String, var until: Long, var wrong: Int = 0)

    private var window: Window? = null
    private var list: List<Phone> = parse(read())
    private val passOn = Tickets(now, TICKET_MS, random)

    // ------------------------------------------------------------------ the code on the TV

    /** The pairing screen opened: a new code. */
    @Synchronized fun openScreen() { window = Window(newCode(), now() + CODE_MS) }

    @Synchronized fun closeScreen() { window = null }

    /** The code to show now, or null when the screen is closed or had too many wrong tries. Makes a new one when it ran out. */
    @Synchronized fun code(): String? {
        val w = window ?: return null
        if (w.wrong >= MAX_WRONG) return null
        if (now() >= w.until) { w.code = newCode(); w.until = now() + CODE_MS }
        return w.code
    }

    // ------------------------------------------------------------------ pairing

    /** [secret] is the code typed or scanned, or a ticket from [ticketFor]. [old] is the token this phone had, if any. */
    @Synchronized fun pair(secret: String, name: String, old: String? = null): Result {
        var via = ""
        if (secret.length > 6) {
            via = passOn.take(secret) ?: return Result.Wrong
            if (list.none { it.id == via }) return Result.Wrong
        } else {
            val w = window ?: return Result.Closed
            if (w.wrong >= MAX_WRONG) return Result.Locked
            if (now() >= w.until) return Result.Closed
            if (!same(w.code, secret)) {
                w.wrong++
                return if (w.wrong >= MAX_WRONG) Result.Locked else Result.Wrong
            }
        }
        // A phone that pairs again takes the place of its old entry.
        val replaced = find(old)?.id
        val rest = list.filter { it.id != replaced && (via.isEmpty() || it.via != via) }
        if (rest.size >= MAX_PHONES) return Result.Full
        if (via.isEmpty()) window = null   // a code works once
        val token = hex(32)
        val p = Phone(hex(8), cleanName(name), date(), tokenHash(token), proofKey(token), via)
        save(rest + p)
        return Result.Paired(p, token)
    }

    /**
     * A short-lived, one-time secret with which the phone app takes over the pairing from the page that is
     * open in the phone's browser. A pairing that was itself passed on can't be passed on again.
     */
    @Synchronized fun ticketFor(phone: Phone): String? = if (phone.via.isEmpty()) passOn.issue(phone.id) else null

    // ------------------------------------------------------------------ paired phones

    @Synchronized fun phones(): List<Phone> = list

    /** The phone this token belongs to, or null. */
    @Synchronized fun find(token: String?): Phone? {
        if (token == null || token.length != 64) return null
        val h = tokenHash(token)
        var hit: Phone? = null
        for (p in list) if (same(p.hash, h)) hit = p   // always looks at all of them
        return hit
    }

    @Synchronized fun knows(id: String) = list.any { it.id == id }

    /** Unpairs a phone, and the app its browser passed the pairing on to. */
    @Synchronized fun remove(id: String) = save(list.filter { it.id != id && it.via != id })

    @Synchronized fun removeAll() = save(emptyList())

    /**
     * Proof that this TV is paired with one of the phone ids in [ids] (comma separated): that id and a
     * signature over the phone's random number and the TV's address. The address is in it so that another
     * device can't pass the answer on as its own.
     */
    @Synchronized fun proof(ids: String, nonce: String, address: String): Pair<String, String>? {
        if (nonce.length !in 16..64) return null
        val wanted = ids.split(',').take(10)
        val p = list.firstOrNull { it.id in wanted } ?: return null
        return p.id to sign(p.proofKey, nonce, address)
    }

    private fun save(l: List<Phone>) {
        list = l
        write(l.joinToString("\n") { listOf(it.id, it.name, it.pairedAt, it.hash, it.proofKey, it.via).joinToString("\t") })
    }

    private fun newCode() = "%06d".format(java.util.Locale.ROOT, random.nextInt(1_000_000))
    private fun hex(bytes: Int) = ByteArray(bytes).also { random.nextBytes(it) }.toHex()

    companion object {
        const val CODE_MS = 5 * 60_000L
        const val MAX_WRONG = 5
        const val MAX_PHONES = 20
        private const val TICKET_MS = 2 * 60_000L

        private fun parse(s: String?): List<Phone> = s.orEmpty().lines().mapNotNull { line ->
            val f = line.split('\t')
            if (f.size != 6 || f[3].length != 64) null
            else Phone(f[0], f[1], f[2].toLongOrNull() ?: 0, f[3], f[4], f[5])
        }

        fun cleanName(s: String) = s.map { if (it.isISOControl() || it.isWhitespace()) ' ' else it }.joinToString("")
            .trim().replace(Regex(" +"), " ").take(40).ifEmpty { "Phone" }

        // The phone app has the same two (TvProof.kt). Neither can be turned back into the token.
        fun tokenHash(token: String) = sha("orbit-token|$token")
        fun proofKey(token: String) = sha("orbit-proof|$token")

        fun sign(proofKey: String, nonce: String, address: String): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(proofKey.toByteArray(), "HmacSHA256"))
            return mac.doFinal("$nonce|$address".toByteArray()).toHex()
        }

        private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).toHex()
        private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
        internal fun same(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
    }
}

/** Random one-purpose secrets that stand for a value and run out after [ttl] ms. */
class Tickets(private val now: () -> Long, private val ttl: Long, private val random: SecureRandom = SecureRandom()) {
    private class Entry(val secret: String, val value: String, val until: Long)
    private var entries = listOf<Entry>()

    @Synchronized fun issue(value: String): String {
        val secret = ByteArray(16).also { random.nextBytes(it) }.joinToString("") { "%02x".format(it) }
        entries = (valid() + Entry(secret, value, now() + ttl)).takeLast(50)
        return secret
    }

    @Synchronized fun get(secret: String): String? = valid().firstOrNull { PhoneAuth.same(it.secret, secret) }?.value

    /** Like [get], but works once. */
    @Synchronized fun take(secret: String): String? = get(secret)?.also { entries = valid().filter { !PhoneAuth.same(it.secret, secret) } }

    private fun valid() = now().let { t -> entries.filter { it.until > t } }
}
