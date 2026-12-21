package com.aeriotv.android.core.media.emby

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.URLEncoder

/**
 * Emby Connect, Emby's own account service: sign in on a TV with a code entered at emby.media/pin,
 * then list the account's servers. Shapes from Emby's official clients (Emby.ApiClient.Java
 * `ConnectService`, Emby.ApiClient.Javascript `connectionmanager.js`); see the fixtures' README.
 *
 * Nothing here is kept: the Connect token is used once to list servers and join one, after which
 * only that server's own token is stored.
 */
class EmbyConnect(
    private val transport: EmbyTransport,
    private val deviceId: String,
    private val version: String,
    private val service: String = SERVICE,
) {
    enum class PinState { WAITING, CONFIRMED, EXPIRED }

    /** A new code for this device, or null when Emby Connect did not answer. */
    suspend fun createPin(): EmbyPin? =
        ok("POST", "$service/pin", form("deviceId" to deviceId))?.parsed(EmbyParser::pinCreated)

    /** Whether [pin] has been entered; null when there was no answer (try again). */
    suspend fun check(pin: EmbyPin): PinState? {
        val body = ok("GET", "$service/pin?deviceId=${enc(pin.deviceId)}&pin=${enc(pin.code)}", null) ?: return null
        return when (body.parsed(EmbyParser::pinConfirmed)) {
            true -> PinState.CONFIRMED
            false -> PinState.WAITING
            null -> PinState.EXPIRED
        }
    }

    /** The account behind an entered code. */
    suspend fun account(pin: EmbyPin): EmbyConnectAccount? =
        ok("POST", "$service/pin/authenticate", form("deviceId" to pin.deviceId, "pin" to pin.code))
            ?.parsed(EmbyParser::pinExchanged)

    /** The servers [account] can use; null when Emby Connect did not answer. */
    suspend fun servers(account: EmbyConnectAccount): List<EmbyConnectServer>? =
        ok("GET", "$service/servers?userId=${enc(account.userId)}", null, account.token)?.parsed(EmbyParser::connectServers)

    private suspend fun ok(method: String, url: String, body: String?, userToken: String? = null): String? {
        val headers = buildMap {
            put("Accept", "application/json")
            put("X-Application", "${EmbyClient.CLIENT}/$version")
            if (userToken != null) put("X-Connect-UserToken", userToken)
        }
        val response = transport.send(method, url, headers, body, TIMEOUT_MS, EmbyTransport.FORM) ?: return null
        return response.body.takeIf { response.status in 200..299 }
    }

    private suspend fun <T> String.parsed(read: (String) -> T): T = withContext(Dispatchers.Default) { read(this@parsed) }

    private fun form(vararg fields: Pair<String, String>) = fields.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }

    private fun enc(value: String) = URLEncoder.encode(value, "UTF-8")

    companion object {
        const val SERVICE = "https://connect.emby.media/service"
        /** Where the person enters the code. */
        const val PIN_PAGE = "emby.media/pin"
        private const val TIMEOUT_MS = 15_000L
    }
}
