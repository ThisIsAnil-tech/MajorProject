package com.guardiantour.app.data

import android.content.Context
import android.os.Build
import android.util.Base64
import com.guardiantour.app.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Logged-in user, device signing key, server URL and cached risk. */
class Session(context: Context, private val secure: SecureStore) {
    private val prefs = context.getSharedPreferences("gt_prefs", Context.MODE_PRIVATE)

    data class User(val id: String, val name: String, val phone: String)

    private val _user = MutableStateFlow(loadUser())
    val user: StateFlow<User?> = _user.asStateFlow()

    var serverUrl: String
        get() = prefs.getString("server_url", null) ?: BuildConfig.API_BASE_URL
        set(v) = prefs.edit().putString("server_url", v.trim().trimEnd('/')).apply()

    val token: String? get() = secure.getString("token")
    val deviceKey: ByteArray? get() = secure.getBytes("device_key")

    var onboarded: Boolean
        get() = prefs.getBoolean("onboarded", false)
        set(v) = prefs.edit().putBoolean("onboarded", v).apply()

    /** Relay other tourists' SOS over the mesh while monitoring (Tier 3). */
    var meshRelay: Boolean
        get() = prefs.getBoolean("mesh_relay", true)
        set(v) = prefs.edit().putBoolean("mesh_relay", v).apply()

    var monitoringWanted: Boolean
        get() = prefs.getBoolean("monitoring_wanted", false)
        set(v) = prefs.edit().putBoolean("monitoring_wanted", v).apply()

    /** Last risk from the server, used for the adaptive threshold when offline. 0 if never fetched. */
    var cachedRisk: Int
        get() = prefs.getInt("risk", 0)
        set(v) = prefs.edit().putInt("risk", v).putLong("risk_at", System.currentTimeMillis()).apply()
    val cachedRiskAt: Long get() = prefs.getLong("risk_at", 0)
    var cachedZoneName: String?
        get() = prefs.getString("zone_name", null)
        set(v) = prefs.edit().putString("zone_name", v).apply()

    /** Number SOS SMS are sent to (from GET /config, can be overridden in Settings). */
    var gatewayNumber: String?
        get() = prefs.getString("gateway_number", null)?.takeIf { it.isNotBlank() }
        set(v) = prefs.edit().putString("gateway_number", v?.trim()).apply()

    /** Gateway mode: this phone receives SOS SMS and forwards them to the server. */
    var gatewayMode: Boolean
        get() = prefs.getBoolean("gateway_mode", false)
        set(v) = prefs.edit().putBoolean("gateway_mode", v).apply()
    var gatewayToken: String?
        get() = secure.getString("gateway_token")
        set(v) = secure.putString("gateway_token", v?.trim()?.takeIf { it.isNotEmpty() })
    var gatewayStatus: String
        get() = prefs.getString("gateway_status", "No SMS forwarded yet") ?: ""
        set(v) = prefs.edit().putString("gateway_status", v).apply()

    private fun loadUser(): User? {
        val id = secure.getString("user_id") ?: return null
        return User(id, prefs.getString("user_name", "") ?: "", prefs.getString("user_phone", "") ?: "")
    }

    /** Save login, then register this phone to get its SOS signing key. */
    suspend fun signIn(api: ApiClient, t: TokenDto) {
        secure.putString("token", t.accessToken)
        secure.putString("user_id", t.user.id)
        prefs.edit().putString("user_name", t.user.name).putString("user_phone", t.user.phone).apply()
        if (secure.getString("key_owner") != t.user.id || deviceKey == null) {
            val dev = api.registerDevice("${Build.MANUFACTURER} ${Build.MODEL}".take(60))
            secure.putBytes("device_key", Base64.decode(dev.deviceKey, Base64.NO_WRAP))
            secure.putString("key_owner", t.user.id)
        }
        _user.value = User(t.user.id, t.user.name, t.user.phone)
    }

    fun signOut() {
        val gwToken = gatewayToken
        secure.clear()
        gatewayToken = gwToken // gateway mode is a property of the phone, not of the user
        prefs.edit().remove("user_name").remove("user_phone").putBoolean("monitoring_wanted", false).apply()
        _user.value = null
    }
}
