package com.guardiantour.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable data class RegisterReq(val name: String, val phone: String, val password: String)
@Serializable data class LoginReq(val phone: String, val password: String)
@Serializable data class UserDto(val id: String, val name: String, val phone: String, val role: String)
@Serializable data class TokenDto(@SerialName("access_token") val accessToken: String, val user: UserDto)
@Serializable data class DeviceReq(val label: String)
@Serializable data class DeviceCreatedDto(val id: String, @SerialName("device_key") val deviceKey: String)
@Serializable data class ContactDto(val id: String? = null, val name: String, val phone: String, val relation: String = "")
@Serializable data class ErrorDto(val detail: kotlinx.serialization.json.JsonElement? = null)

@Serializable
data class RiskDto(
    val risk: Int,
    val components: Map<String, Int?>,
    @SerialName("in_high_risk_zone") val inHighRiskZone: Boolean,
    val zone: ZoneRef? = null,
)

@Serializable data class ZoneRef(val id: String, val name: String, @SerialName("min_risk") val minRisk: Int)

/** Protocol v1 JSON body (docs/sos-protocol.md §4.1). */
@Serializable
data class SosPayload(
    val v: Int = 1,
    @SerialName("sos_id") val sosId: String,
    @SerialName("user_id") val userId: String,
    val lat: Double,
    val lon: Double,
    @SerialName("accuracy_m") val accuracyM: Int,
    val trigger: String,
    val confidence: Int?,
    val risk: Int,
    @SerialName("created_at") val createdAt: Long,
    val sig: String,
    val tier: String = "INTERNET",
    @SerialName("hop_count") val hopCount: Int = 0,
    @SerialName("battery_pct") val batteryPct: Int? = null,
)

@Serializable
data class SosAcceptedDto(
    @SerialName("event_id") val eventId: String,
    @SerialName("sos_id") val sosId: String,
    val duplicate: Boolean,
    val status: String,
)

@Serializable
data class SosEventDto(
    val id: String,
    @SerialName("sos_id") val sosId: String,
    val trigger: String,
    val status: String,
    @SerialName("first_tier") val firstTier: String,
    @SerialName("received_at") val receivedAt: String,
)

@Serializable data class ConfigDto(@SerialName("sms_gateway_number") val smsGatewayNumber: String? = null)
@Serializable data class GatewaySmsReq(val from: String, val body: String)
@Serializable data class OutboundSmsDto(val id: String, val to: String, val body: String, val attempts: Int = 0)
@Serializable data class SmsResultReq(val ok: Boolean, val error: String? = null)
