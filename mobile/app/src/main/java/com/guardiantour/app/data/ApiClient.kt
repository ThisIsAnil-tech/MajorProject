package com.guardiantour.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/** HTTP error from the backend (status code + readable message). Network failures throw IOException. */
class ApiException(val code: Int, message: String) : Exception(message)

class ApiClient(
    private val baseUrl: () -> String,
    private val token: () -> String?,
    timeoutSeconds: Long = 15,
) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(timeoutSeconds, TimeUnit.SECONDS)
        .readTimeout(timeoutSeconds, TimeUnit.SECONDS)
        .writeTimeout(timeoutSeconds, TimeUnit.SECONDS)
        .build()
    private val jsonType = "application/json".toMediaType()

    companion object {
        val json = Json { ignoreUnknownKeys = true; explicitNulls = true; encodeDefaults = true }
    }

    private suspend fun <T> call(
        method: String,
        path: String,
        body: RequestBody? = null,
        out: KSerializer<T>?,
        auth: Boolean = true,
        headers: Map<String, String> = emptyMap(),
    ): T? = withContext(Dispatchers.IO) {
        val payload = body ?: if (method == "GET" || method == "DELETE") null else ByteArray(0).toRequestBody(null)
        val b = Request.Builder().url(baseUrl().trimEnd('/') + path).method(method, payload)
        if (auth) token()?.let { b.header("Authorization", "Bearer $it") }
        headers.forEach { (k, v) -> b.header(k, v) }
        http.newCall(b.build()).execute().use { r ->
            val text = r.body.string()
            if (!r.isSuccessful) throw ApiException(r.code, readable(text) ?: "HTTP ${r.code}")
            if (out == null || text.isBlank()) null else json.decodeFromString(out, text)
        }
    }

    private fun readable(text: String): String? = try {
        when (val d = json.decodeFromString(ErrorDto.serializer(), text).detail) {
            is JsonPrimitive -> d.content
            is JsonArray -> d.joinToString("; ") { ((it as? JsonObject)?.get("msg") as? JsonPrimitive)?.content ?: it.toString() }
            else -> null
        }
    } catch (e: Exception) { null }

    private inline fun <reified T> body(v: T, s: KSerializer<T>) = json.encodeToString(s, v).toRequestBody(jsonType)

    suspend fun register(r: RegisterReq) = call("POST", "/api/v1/auth/register", body(r, RegisterReq.serializer()), TokenDto.serializer(), auth = false)!!
    suspend fun login(r: LoginReq) = call("POST", "/api/v1/auth/login", body(r, LoginReq.serializer()), TokenDto.serializer(), auth = false)!!
    suspend fun registerDevice(label: String) = call("POST", "/api/v1/devices", body(DeviceReq(label), DeviceReq.serializer()), DeviceCreatedDto.serializer())!!

    suspend fun contacts() = call("GET", "/api/v1/contacts", null, ListSerializer(ContactDto.serializer()))!!
    suspend fun addContact(c: ContactDto) = call("POST", "/api/v1/contacts", body(c.copy(id = null), ContactDto.serializer()), ContactDto.serializer())!!
    suspend fun deleteContact(id: String) { call<Unit>("DELETE", "/api/v1/contacts/$id", null, null) }

    suspend fun risk(lat: Double, lon: Double) = call("GET", "/api/v1/risk?lat=$lat&lon=$lon", null, RiskDto.serializer())!!

    /** Login is optional for SOS: the signature is what the server checks. */
    suspend fun sendSos(p: SosPayload) = call("POST", "/api/v1/sos", body(p, SosPayload.serializer()), SosAcceptedDto.serializer())!!
    suspend fun cancelSos(sosId: String) { call<Unit>("POST", "/api/v1/sos/$sosId/cancel", null, null) }
    suspend fun mySos() = call("GET", "/api/v1/sos/mine?limit=20", null, ListSerializer(SosEventDto.serializer()))!!

    suspend fun zones(minLon: Double, minLat: Double, maxLon: Double, maxLat: Double) =
        call("GET", "/api/v1/zones?bbox=$minLon,$minLat,$maxLon,$maxLat", null, ListSerializer(com.guardiantour.app.geo.Zone.serializer()))!!
    suspend fun config() = call("GET", "/api/v1/config", null, ConfigDto.serializer(), auth = false)!!

    /** Gateway mode: forward a received SOS SMS. Returns the HTTP status code. */
    suspend fun forwardSms(from: String, body: String, gatewayToken: String): Int = withContext(Dispatchers.IO) {
        val req = Request.Builder().url(baseUrl().trimEnd('/') + "/api/v1/sms/inbound")
            .header("X-Gateway-Token", gatewayToken)
            .post(body(GatewaySmsReq(from, body), GatewaySmsReq.serializer())).build()
        http.newCall(req).execute().use { it.code }
    }

    /** Gateway mode: claim contact SMS the server wants this phone to send. */
    suspend fun gatewayOutbound(gatewayToken: String) = call(
        "GET", "/api/v1/sms/outbound?limit=10", null, ListSerializer(OutboundSmsDto.serializer()),
        auth = false, headers = mapOf("X-Gateway-Token" to gatewayToken),
    )!!

    suspend fun gatewayReport(id: String, ok: Boolean, error: String?, gatewayToken: String) {
        call<Unit>(
            "POST", "/api/v1/sms/outbound/$id/result", body(SmsResultReq(ok, error), SmsResultReq.serializer()), null,
            auth = false, headers = mapOf("X-Gateway-Token" to gatewayToken),
        )
    }

    fun isNetworkError(e: Throwable) = e is IOException
}
