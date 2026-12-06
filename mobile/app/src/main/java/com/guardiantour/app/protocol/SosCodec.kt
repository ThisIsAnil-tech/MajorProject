package com.guardiantour.app.protocol

import java.nio.ByteBuffer
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs
import kotlin.math.floor

/** SOS protocol v1 — Kotlin port of backend/app/protocol/sos_codec.py. See docs/sos-protocol.md. */
enum class Trigger(val code: Char) {
    SCREAM('S'), GLASS_BREAK('G'), GPS_STOPPAGE('P'), MANUAL('M');

    val isAudio get() = this == SCREAM || this == GLASS_BREAK

    companion object {
        fun fromCode(c: Char) = entries.firstOrNull { it.code == c } ?: throw SosFormatException("unknown trigger code")
    }
}

enum class Tier { INTERNET, SMS, MESH }

class SosFormatException(msg: String) : IllegalArgumentException(msg)

data class SignedFields(
    val sosId: UUID,
    val userId: String,
    val lat: Double,
    val lon: Double,
    val accuracyM: Int,
    val trigger: Trigger,
    val confidence: Int?,
    val risk: Int,
    val createdAt: Long,
) {
    init {
        if (!USER_ID_RE.matches(userId)) throw SosFormatException("user_id must be 24 lower-case hex chars")
        if (lat !in -90.0..90.0) throw SosFormatException("lat out of range")
        if (lon !in -180.0..180.0) throw SosFormatException("lon out of range")
        if (accuracyM !in 0..1_000_000) throw SosFormatException("accuracy_m out of range")
        if (risk !in 0..100) throw SosFormatException("risk out of range")
        if (createdAt < 0) throw SosFormatException("created_at must be >= 0")
        if (trigger.isAudio) {
            if (confidence == null || confidence !in 0..100) throw SosFormatException("audio triggers need confidence 0-100")
        } else if (confidence != null) {
            throw SosFormatException("confidence must be null for non-audio triggers")
        }
    }

    companion object {
        private val USER_ID_RE = Regex("^[0-9a-f]{24}$")
    }
}

object SosCodec {
    const val MAGIC = "GT1"
    private const val SIG_BYTES = 12
    private val COORD_RE = Regex("^-?\\d{1,3}\\.\\d{5}$")
    private val INT_RE = Regex("^\\d{1,10}$")
    private val B64_RE = Regex("^[A-Za-z0-9_-]+$")
    private val enc = Base64.getUrlEncoder().withoutPadding()
    private val dec = Base64.getUrlDecoder()

    fun encodeSosId(id: UUID): String =
        enc.encodeToString(ByteBuffer.allocate(16).putLong(id.mostSignificantBits).putLong(id.leastSignificantBits).array())

    fun decodeSosId(text: String): UUID {
        if (text.length != 22 || !B64_RE.matches(text)) throw SosFormatException("sos id must be 22 base64url chars")
        val raw = try { dec.decode(text) } catch (e: IllegalArgumentException) { throw SosFormatException("bad sos id") }
        if (raw.size != 16) throw SosFormatException("sos id must decode to 16 bytes")
        val bb = ByteBuffer.wrap(raw)
        return UUID(bb.long, bb.long)
    }

    /** floor(deg * 100000 + 0.5) on doubles — identical to the Python reference. */
    fun coordE5(value: Double): Long = floor(value * 100000.0 + 0.5).toLong()

    /** Round to the 5-decimal value that is actually signed (send this in JSON). */
    fun roundCoord(value: Double): Double = coordE5(value) / 100000.0

    fun fmtCoord(value: Double): String {
        val n = coordE5(value)
        val sign = if (n < 0) "-" else ""
        val a = abs(n)
        return "$sign${a / 100000}.${(a % 100000).toString().padStart(5, '0')}"
    }

    fun canonical(f: SignedFields): String = listOf(
        MAGIC,
        encodeSosId(f.sosId),
        f.userId,
        fmtCoord(f.lat),
        fmtCoord(f.lon),
        f.accuracyM.toString(),
        f.trigger.code.toString(),
        f.confidence?.toString() ?: "-",
        f.risk.toString(),
        f.createdAt.toString(),
    ).joinToString(";")

    fun sign(f: SignedFields, deviceKey: ByteArray): String {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(deviceKey, "HmacSHA256")) }
        return enc.encodeToString(mac.doFinal(canonical(f).toByteArray(Charsets.UTF_8)).copyOf(SIG_BYTES))
    }

    fun toSms(f: SignedFields, deviceKey: ByteArray): String = "${canonical(f)};${sign(f, deviceKey)}"

    fun parseSms(text: String): Pair<SignedFields, String> {
        val p = text.trim().split(";")
        if (p.size != 11 || p[0] != MAGIC) throw SosFormatException("not a GT1 SOS message")
        val (_, sid, userId, lat, lon) = p
        val acc = p[5]; val trig = p[6]; val conf = p[7]; val risk = p[8]; val ts = p[9]; val sig = p[10]
        if (!COORD_RE.matches(lat) || !COORD_RE.matches(lon)) throw SosFormatException("coords must have 5 decimals")
        for (v in listOf(acc, risk, ts)) if (!INT_RE.matches(v)) throw SosFormatException("bad integer field")
        if (trig.length != 1) throw SosFormatException("unknown trigger code")
        if (conf != "-" && !INT_RE.matches(conf)) throw SosFormatException("bad confidence")
        if (sig.length != 16 || !B64_RE.matches(sig)) throw SosFormatException("bad signature format")
        return SignedFields(
            sosId = decodeSosId(sid), userId = userId, lat = lat.toDouble(), lon = lon.toDouble(),
            accuracyM = acc.toInt(), trigger = Trigger.fromCode(trig[0]),
            confidence = if (conf == "-") null else conf.toInt(), risk = risk.toInt(), createdAt = ts.toLong(),
        ) to sig
    }

    /** A*-guided relay cost, paper Eq. (10). */
    fun relayCost(hopCount: Int, hasConnectivity: Boolean, hopsToGateway: Int?, ttl: Int = 8): Int =
        hopCount + when {
            hasConnectivity -> 0
            hopsToGateway == null -> ttl
            else -> hopsToGateway + 1
        }
}
