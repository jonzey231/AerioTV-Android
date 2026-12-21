package com.aeriotv.android.core.network

import io.ktor.client.plugins.timeout
import kotlinx.serialization.json.decodeToSequence
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.ExperimentalSerializationApi
import io.ktor.utils.io.jvm.javaio.toInputStream
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.request.prepareGet
import com.aeriotv.android.BuildConfig
import com.aeriotv.android.feature.ondemand.vodMeasuredDescriptors
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import io.ktor.client.request.accept
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Url
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Minimal Dispatcharr REST client for Phase 4a. Mirrors iOS DispatcharrAPI
 * (Aerio/Networking/StreamingAPIs.swift) but only the endpoints needed for the
 * channel list: groups + channels + version. EPG, VOD, recordings, and the
 * user/pass JWT flow land in later phases.
 *
 * Auth header strategy (iOS lines 778-829): for API-key mode send BOTH
 *   `X-API-Key: <key>` AND `Authorization: ApiKey <key>`
 * to maximise compatibility with locked-down reverse proxies (the Freyguy1975
 * Synology case in v1.6.22). Bearer / auto-detect lands in Phase 4b alongside
 * the username-and-password JWT flow.
 *
 * Response shapes can be either a flat array OR a paginated wrapper
 *   `{count, next, previous, results: [...]}`
 * depending on whether the `page` query param is present. We don't request
 * pagination, so flat arrays are the common case; the helper handles both.
 */
/** Task #49: Dispatcharr auth header shapes (iOS DispatcharrAuthHeaderMode
 *  raw values). [AUTH_MODE_BOTH] is the legacy dual shape and the meaning of
 *  the empty string persisted on pre-v23 PlaylistEntity rows. */
const val AUTH_MODE_BOTH = "both"
const val AUTH_MODE_XAPIKEY = "xapikey"
const val AUTH_MODE_BEARER = "bearer"

/** Upper bound on the DRF `next`-cursor walk in fetchListOrResults. DRF's
 *  default PAGE_SIZE is 50, so 200 pages covers a 10k-channel server with
 *  headroom while still terminating on a server that echoes a cyclic
 *  cursor. Hitting the cap logs a warning rather than failing. */
private const val MAX_LIST_PAGES = 200

/**
 * Dispatcharr's own key check refused the key (ApiKeyAuthentication): "Invalid
 * API key" for an unknown key, "User inactive" for the key of a deactivated
 * account. Both are final for every header shape, and the server counts each
 * one against its per-IP failed-key limit (10 per minute), so the probe stops
 * at the first. Trying the other shapes for "User inactive" cost two more
 * counted failures per call and could lock out every device on the network.
 */
internal fun isDispatcharrInvalidKeyBody(body: String): Boolean =
    body.contains("Invalid API key", ignoreCase = true) ||
        body.contains("User inactive", ignoreCase = true)

/**
 * A best-effort call's [runCatching] result as "no answer" (null), except a
 * rejected key and a cancellation: those are rethrown, so the key broker can
 * hold a rejected key and a cancelled caller really stops.
 */
internal fun <T> Result<T?>.orNullKeepingAuthFailures(): T? = getOrElse { t ->
    if (t is DispatcharrError.Unauthorized || t is kotlinx.coroutines.CancellationException) throw t
    null
}

/**
 * One in-flight run per key: concurrent callers for the same key await the
 * first caller's result instead of running their own (owner 2026-11-10: only
 * one caller probes a given key at a time). A leader that is cancelled hands
 * the run to the next waiter rather than failing the others.
 */
internal class SingleFlight<K : Any, V> {
    private val inFlight = java.util.concurrent.ConcurrentHashMap<K, kotlinx.coroutines.CompletableDeferred<V>>()

    suspend fun run(key: K, block: suspend () -> V): V {
        while (true) {
            val mine = kotlinx.coroutines.CompletableDeferred<V>()
            val running = inFlight.putIfAbsent(key, mine)
            if (running == null) {
                try {
                    val value = block()
                    mine.complete(value)
                    return value
                } catch (t: Throwable) {
                    mine.completeExceptionally(t)
                    throw t
                } finally {
                    inFlight.remove(key, mine)
                }
            }
            try {
                return running.await()
            } catch (c: kotlinx.coroutines.CancellationException) {
                // Our own cancellation ends here; the leader's means run it ourselves.
                if (kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.isActive == false) throw c
            }
        }
    }

    /** Runs in flight right now (tests). */
    val size: Int get() = inFlight.size
}

@Singleton
class DispatcharrClient @Inject constructor() {

    /** One VOD page decode at a time: the catalog walk otherwise decodes movie
     *  and series pages in parallel on IO threads and starves rendering on
     *  4-core TV boxes (Streamer 2026-09-03). */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val vodDecodeDispatcher = Dispatchers.IO.limitedParallelism(1)

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    /** Lazy, and first built off the main thread: Ktor's plugins go through Kotlin reflection, 0.15 to
     *  0.2 s on a Chromecast HD while profiled, and this class is injected before the first frame. */
    private val client by lazy { newClient() }

    init {
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch { runCatching { client } }
    }

    private fun newClient() = HttpClient(OkHttp) {
        installSanitizedLogging()
        // 429 pause and (later) the rejected-key gate: DispatcharrRequestGate.
        install(DispatcharrGatePlugin)
        // Ktor's HttpRedirect drops only Authorization on a hop to another
        // host: the shared rule drops X-API-Key and Cookie too, and drops all
        // three on https-to-http.
        install(RedirectAuthRule.Ktor)
        install(HttpTimeout) {
            requestTimeoutMillis = 60_000
            connectTimeoutMillis = 15_000
            socketTimeoutMillis = 60_000
        }
        install(ContentNegotiation) {
            json(json)
        }
        engine {
            // Phase 131: Concurrency gate at the OkHttp dispatcher. Default
            // OkHttp caps are maxRequests=64 / maxRequestsPerHost=5 - plenty
            // for any single host. Dispatcharr deployments are commonly behind
            // a reverse proxy on a Synology / Raspberry Pi / etc., which sheds
            // connections under bursty parallel load (e.g. the category-
            // enrichment fan-out + EPG grid fetch + channel list refresh + 50
            // Coil logo requests all firing concurrently on a cold launch).
            // That manifests as UI stutter (the "slow / stuttery / laggy"
            // complaint) because each shed connection retries / times out and
            // blocks the calling coroutine. Capping concurrency in one place
            // here keeps every code path well-behaved without scattering
            // Semaphore.withPermit{} across 20+ call sites.
            config {
                dispatcher(
                    Dispatcher().apply {
                        // Cap TOTAL concurrent requests at 4 (covers the rare
                        // case where multiple hosts are in play - LAN + WAN +
                        // logo CDN), and per-host at 2 so any single
                        // Dispatcharr server gets at most two parallel
                        // requests in flight.
                        maxRequests = 4
                        maxRequestsPerHost = 2
                    },
                )
            }
        }
    }

    /**
     * Bare OkHttp client used only by [resolveVODStreamUrl]. Disables both
     * HTTP and HTTPS redirect-following at the engine level so the `Location`
     * header on Dispatcharr's 301 is readable to us. Ktor's wrapper currently
     * hangs when both `followRedirects = false` and the HttpRedirect plugin
     * are configured, so we drop down to OkHttp directly for this one call.
     */
    private val noRedirectOkHttp: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .addInterceptor(HeldRouteGate.interceptor)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /**
     * POST /api/accounts/token/ - exchanges admin username + password for a JWT pair.
     * Mirrors iOS DispatcharrAPI.login (DispatcharrDirectConnect.swift lines 319-378).
     * The returned access token has ~30 min TTL; refresh token ~24 h.
     *
     * Throws [DispatcharrError.InvalidCredentials] on 401/403 (the user typed the
     * wrong password, message carries the Dashboard-vs-XC distinction so the
     * UX shows the actionable copy iOS line 296 spells out),
     * [DispatcharrError.UnexpectedResponse] on a 200 OK whose body isn't JWT
     * shaped (catches the SPA-shell case where the URL points at a non-Dispatcharr
     * host that 200s with HTML), and [DispatcharrError.Transport] on every other
     * network or HTTP failure.
     */
    suspend fun login(
        baseUrl: String,
        username: String,
        password: String,
        /** The held sign-in form: may reach a held Child's playlist (item 8). */
        childSealBypass: Boolean = false,
    ): JwtPair {
        // A 429 earlier in the throttle window: do not spend another attempt
        // (each one re-arms nothing but still counts against the user's IP).
        DispatcharrLoginGate.serverParkedSeconds(baseUrl).takeIf { it > 0 }?.let { left ->
            val reason = DispatcharrLoginGate.parkedReason(baseUrl)
            android.util.Log.i("DispatcharrAuthBroker", "[AUTH] login throttled by the server ($reason); next attempt in ${left}s")
            throw DispatcharrError.LoginThrottled(left, reason)
        }
        val response: HttpResponse = try {
            client.post("${baseUrl.trimEnd('/')}/api/accounts/token/") {
                contentType(ContentType.Application.Json)
                accept(ContentType.Application.Json)
                header("User-Agent", userAgentForUrl(baseUrl))
                setBody(LoginRequest(username = username, password = password))
                if (childSealBypass) attributes.put(BypassChildSeal, true)
            }
        } catch (t: Throwable) {
            throw DispatcharrError.Transport(
                "Login transport error: ${t.message ?: t::class.simpleName}",
            )
        }
        val code = response.status.value
        if (code == 401 || code == 403) {
            throw DispatcharrError.InvalidCredentials(
                "Invalid username or password. AerioTV uses your Dispatcharr " +
                    "Dashboard password (System -> Users -> Account tab), " +
                    "not your Dispatcharr XC password.",
            )
        }
        if (code == 429) {
            // Dispatcharr throttles /api/accounts/token/. A second login
            // close on the heels of the first (verify + warmup) trips it,
            // and the generic transport copy sent users chasing URL and
            // credential problems that did not exist (Discord 2026-08-16,
            // iOS twin fixed the same day). Self-clearing: say WAIT, and
            // park every login to this server until Retry-After.
            val secs = DispatcharrRequestGate.parseRetryAfter(response.headers["Retry-After"])
            val reason = rateLimitReasonOf(runCatching { response.bodyAsText().take(300) }.getOrNull())
            DispatcharrLoginGate.parkServer(baseUrl, secs, reason)
            throw DispatcharrError.LoginThrottled(secs, reason)
        }
        if (!response.status.isSuccess()) {
            throw DispatcharrError.Transport("Login transport error: HTTP $code")
        }
        return try {
            response.body()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Ktor 3 wraps decode failures in JsonConvertException, and a
            // non-Dispatcharr URL answering 200 HTML throws
            // NoTransformationFoundException; neither is a
            // SerializationException, so catch broadly and name the step.
            throw DispatcharrError.UnexpectedResponse(
                "Server returned an unexpected response shape during login" +
                    "${missingFieldSuffix(e)}. " +
                    "Verify the URL points at a Dispatcharr 0.23.0 or newer instance.",
            )
        }
    }

    /**
     * POST /api/accounts/token/refresh/ - exchange a refresh token for a fresh
     * access token. Mirrors iOS DispatcharrAPI.refreshAccessToken
     * (DispatcharrDirectConnect.swift lines 384-414). The refresh token is NOT
     * rotated by the server; only a new access token is emitted, so the caller
     * keeps reusing the existing refresh until it itself expires (24h+ idle).
     *
     * Throws [DispatcharrError.RefreshExpired] on 401/403 (refresh token stale,
     * caller should fall back to a fresh login from saved credentials),
     * [DispatcharrError.Transport] on any other failure.
     */
    suspend fun refreshAccessToken(baseUrl: String, refresh: String): String {
        val response: HttpResponse = try {
            client.post("${baseUrl.trimEnd('/')}/api/accounts/token/refresh/") {
                contentType(ContentType.Application.Json)
                accept(ContentType.Application.Json)
                header("User-Agent", userAgentForUrl(baseUrl))
                setBody(RefreshRequest(refresh = refresh))
            }
        } catch (t: Throwable) {
            throw DispatcharrError.Transport(
                "Refresh transport error: ${t.message ?: t::class.simpleName}",
            )
        }
        val code = response.status.value
        if (code == 401 || code == 403) {
            throw DispatcharrError.RefreshExpired(
                "Refresh token expired. AerioTV will re-authenticate from saved credentials.",
            )
        }
        if (code == 429) {
            val secs = DispatcharrRequestGate.parseRetryAfter(response.headers["Retry-After"])
            val reason = rateLimitReasonOf(runCatching { response.bodyAsText().take(300) }.getOrNull())
            DispatcharrLoginGate.parkServer(baseUrl, secs, reason)
            throw DispatcharrError.LoginThrottled(secs, reason)
        }
        if (!response.status.isSuccess()) {
            throw DispatcharrError.Transport("Refresh transport error: HTTP $code")
        }
        val body: RefreshResponse = try {
            response.body()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw DispatcharrError.UnexpectedResponse(
                "Token refresh returned an unexpected response shape${missingFieldSuffix(e)}.",
            )
        }
        return body.access
    }

    /**
     * GET /api/accounts/users/me/ with Bearer access token. Used after [login]
     * to extract the user's `api_key` so subsequent calls can run via the
     * stable X-API-Key path. Mirrors iOS DispatcharrAPI.fetchCurrentUser
     * (DispatcharrDirectConnect.swift line 421-435).
     */
    suspend fun fetchCurrentUserApiKey(baseUrl: String, accessToken: String, childSealBypass: Boolean = false): String {
        val response: HttpResponse = try {
            client.get("${baseUrl.trimEnd('/')}/api/accounts/users/me/") {
                accept(ContentType.Application.Json)
                header("Authorization", "Bearer $accessToken")
                header("User-Agent", userAgentForUrl(baseUrl))
                if (childSealBypass) attributes.put(BypassChildSeal, true)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: DispatcharrError) {
            // The request gate's own answer (a 429 pause): keep its type and copy.
            throw e
        } catch (t: Throwable) {
            throw DispatcharrError.Transport(
                "Couldn't read user profile: ${t.message ?: t::class.simpleName}",
            )
        }
        if (!response.status.isSuccess()) {
            throw DispatcharrError.Transport("Couldn't read user profile: HTTP ${response.status.value}")
        }
        val me: MeResponse = try {
            response.body()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw DispatcharrError.UnexpectedResponse(
                "Sign-in succeeded but the user profile response was " +
                    (missingFieldName(e)?.let { "missing '$it'" } ?: "not in the expected shape") +
                    ". Verify the server is Dispatcharr 0.23.0 or newer.",
            )
        }
        // An account without an api_key is a fixable server-side state, not
        // a protocol mismatch: superusers created before Dispatcharr's
        // api_key-minting path carry none (Discord 2026-08-16). Name the
        // fix instead of the generic "unexpected shape" copy.
        return me.apiKey?.takeIf { it.isNotBlank() }
            ?: throw DispatcharrError.NoApiKey(
                "The Dispatcharr account '${me.username}' has no API key. In " +
                    "Dispatcharr, open System, then Users, edit this user, and " +
                    "generate an API key, then try again.",
            )
    }

    /**
     * Best-effort fetch of the connected user's Dispatcharr account level via
     * GET /api/accounts/users/me/ with the X-API-Key (10 = admin, 1 = standard,
     * 0 = streamer). Only admins (>= 10) can create server-side recordings, so
     * this gates the Record affordances. Returns null on any failure (transport,
     * non-2xx, missing field) so the caller can fall back to the
     * recording-capable default. Mirrors iOS d8aa76b user_level capture.
     */
    suspend fun fetchUserLevel(baseUrl: String, apiKey: String): Int? = runCatching {
        val url = "${baseUrl.trimEnd('/')}/api/accounts/users/me/"
        val response = client.get(url) { applyAuth(apiKey) }
        if (!response.status.isSuccess()) return@runCatching null
        val me: MeResponse = response.body()
        // A Dispatcharr superuser / staff account is a functional admin even
        // when its custom user_level is still 0 (STREAMER) or 1 (STANDARD):
        // Django superusers created before Dispatcharr v0.20.0 (or via the API)
        // never had user_level defaulted to 10. Treat is_superuser / is_staff as
        // admin so a real admin is never demoted below the server-recording bar
        // (user_level >= 10). Mirrors Dispatcharr's own pre-v0.20.0
        // is_superuser/is_staff admin checks.
        val computed = if (me.isSuperuser || me.isStaff) 10 else me.userLevel
        if (computed == null || computed >= 10) return@runCatching computed
        // The flags above only exist in Dispatcharr's /me/ payload since
        // 2025-06 (serializer commit 1e91dd75); on older servers a legacy
        // superuser reads as plain user_level 0 here and every admin
        // surface (server DVR destination, Comskip, Switch Stream,
        // future-program Record) silently vanishes - Discord field
        // report 2026-07-11, an admin API key saw only "This device".
        // Settle sub-admin levels with a capability probe: the users
        // LIST endpoint is IsAdmin-gated server-side, so a 2xx proves
        // admin regardless of what /me/ claims. Runs only at playlist
        // load/refresh, so the extra request is negligible.
        val probe = client.get("${baseUrl.trimEnd('/')}/api/accounts/users/") { applyAuth(apiKey) }
        if (probe.status.isSuccess()) 10 else computed
    }.getOrNull()

    /**
     * Best-effort fetch of the connected account's ASSIGNED Channel Profile
     * id(s) (/api/accounts/users/me/ `channel_profiles`). A non-empty result is
     * a child-safety filter: the load path keeps only channels in the union of
     * these profiles' memberships. Returns null on ANY failure (transport,
     * non-2xx, decode) so the caller falls back to the persisted snapshot rather
     * than treating a network blip as "no profile = show all" (that would defeat
     * the fail-closed policy). An EMPTY list is a real result (account has no
     * profile = admin = show all). Mirrors iOS 1cc51fc59 self-heal.
     */
    /**
     * Dispatcharr 0.30 granular permissions from /api/accounts/users/me/
     * custom_properties: dvr_access (none / view / manage), vod_movies_enabled,
     * vod_series_enabled, catchup_enabled. Absent keys keep the server defaults
     * (only an explicit false disables; dvr_access absent = null so the caller
     * derives it from the level). Null on ANY failure so a transient error
     * never clobbers a persisted value. Mirrors iOS DispatcharrUser 5d7763e.
     */
    /** Outcome of [checkApiKey]. */
    sealed interface KeyCheck {
        data object Accepted : KeyCheck
        /** 401/403, or a key the gate already holds as rejected (nothing sent). */
        data object Rejected : KeyCheck
        /** No verdict: [retryAfterSeconds] set for a 429, null for a network error or any other status. */
        data class Unknown(val retryAfterSeconds: Long?) : KeyCheck
    }

    /**
     * One authenticated GET of /api/accounts/users/me/ (the lightest call
     * that needs a valid key; already in the README path tables) with
     * exactly [apiKey]. The "Set up another device" sender runs it before
     * handing a key over, so it never sends one the server refuses.
     */
    suspend fun checkApiKey(baseUrl: String, apiKey: String): KeyCheck = try {
        val response = client.get("${baseUrl.trimEnd('/')}/api/accounts/users/me/") { applyAuth(apiKey) }
        when (response.status.value) {
            in 200..299 -> KeyCheck.Accepted.also { DispatcharrRequestGate.clearKey(apiKey) }
            401, 403 -> KeyCheck.Rejected
            else -> KeyCheck.Unknown(null)
        }
    } catch (c: kotlinx.coroutines.CancellationException) {
        throw c
    } catch (k: DispatcharrError.KeyRejected) {
        KeyCheck.Rejected
    } catch (r: DispatcharrError.RateLimited) {
        KeyCheck.Unknown(r.retryAfterSeconds)
    } catch (t: Throwable) {
        KeyCheck.Unknown(null)
    }

    /** Outcome of [checkMe]. */
    sealed interface MeCheck {
        data class Ok(val me: MeResponse) : MeCheck
        /** 401/403, or a key the gate already holds as rejected (nothing sent). */
        data object Rejected : MeCheck
        /** No answer: a network error, a 429 pause, or any other status. */
        data object Unreachable : MeCheck
    }

    /**
     * The same-server check after a playlist's address changed (A-APP-1):
     * one GET of /api/accounts/users/me/ (already in the README path tables)
     * at exactly [baseUrl] with exactly [apiKey], through the request gate.
     * Unlike [fetchMe] it tells a refused key from no answer.
     */
    suspend fun checkMe(baseUrl: String, apiKey: String): MeCheck = try {
        val response = client.get("${baseUrl.trimEnd('/')}/api/accounts/users/me/") { applyAuth(apiKey); attributes.put(BypassChildSeal, true) }
        when (response.status.value) {
            in 200..299 -> runCatching { MeCheck.Ok(response.body<MeResponse>()) }.getOrElse { MeCheck.Unreachable }
            401, 403 -> MeCheck.Rejected
            else -> MeCheck.Unreachable
        }
    } catch (c: kotlinx.coroutines.CancellationException) {
        throw c
    } catch (k: DispatcharrError.KeyRejected) {
        MeCheck.Rejected
    } catch (t: Throwable) {
        MeCheck.Unreachable
    }

    /** Profiles: the full /api/accounts/users/me/ record for the user [apiKey]
     *  authenticates as, or null on any failure. */
    suspend fun fetchMe(
        baseUrl: String,
        apiKey: String,
        childSealBypass: Boolean = false,
        /** An explicit check of this key (a sign-in just issued it): sent as is, past the held-key gate. */
        keyCheck: Boolean = false,
    ): MeResponse? = runCatching {
        val response = client.get("${baseUrl.trimEnd('/')}/api/accounts/users/me/") {
            applyAuth(apiKey)
            if (childSealBypass) attributes.put(BypassChildSeal, true)
            if (keyCheck) attributes.put(BypassKeyGate, true)
        }
        if (!response.status.isSuccess()) return@runCatching null
        response.body<MeResponse>()
    }.getOrNull()

    /**
     * Profiles > Add Profile: GET /api/accounts/users/ with the ADMIN profile's
     * key. Accepts a bare array or a paginated {"results": [...]} body.
     * Throws [DispatcharrError.Transport] with the HTTP code on a non-2xx
     * (a non-admin key answers 403).
     */
    suspend fun listUsers(baseUrl: String, apiKey: String): List<DispatcharrUserSummary> {
        val response = client.get("${baseUrl.trimEnd('/')}/api/accounts/users/") { applyAuth(apiKey) }
        if (!response.status.isSuccess()) {
            throw DispatcharrError.Transport("Users list: HTTP ${response.status.value}")
        }
        val root: JsonElement = response.body()
        val rows = when (root) {
            is JsonArray -> root
            is JsonObject -> root["results"] as? JsonArray ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        val lenient = Json { ignoreUnknownKeys = true; isLenient = true }
        return rows.mapNotNull { runCatching { lenient.decodeFromJsonElement(DispatcharrUserSummary.serializer(), it) }.getOrNull() }
    }

    // ---- Dispatcharr Sync: per-user App Data (Dispatcharr PR 1824) ----

    /** One App Data response: HTTP status, the server's `code` on an error, and the body. */
    data class AppDataResult(val status: Int, val code: String?, val body: String?) {
        val ok: Boolean get() = status in 200..299
    }

    private suspend fun appDataResult(r: HttpResponse): AppDataResult {
        val text = runCatching { r.bodyAsText() }.getOrNull()
        val code = if (r.status.isSuccess()) null else runCatching {
            (json.parseToJsonElement(text.orEmpty()) as? JsonObject)?.get("code")?.let { (it as? JsonPrimitive)?.contentOrNull }
        }.getOrNull()
        return AppDataResult(r.status.value, code, text)
    }

    private fun appDataUrl(baseUrl: String, key: String?): String =
        "${baseUrl.trimEnd('/')}/api/accounts/users/me/app-data/" + (key?.let { "$it/" } ?: "")

    /** GET /api/accounts/users/me/app-data/ (keys and sizes). */
    suspend fun appDataList(baseUrl: String, apiKey: String): AppDataResult =
        appDataResult(client.get(appDataUrl(baseUrl, null)) { applyAuth(apiKey) })

    /** GET /api/accounts/users/me/app-data/<key>/. */
    suspend fun appDataGet(baseUrl: String, apiKey: String, key: String): AppDataResult =
        appDataResult(client.get(appDataUrl(baseUrl, key)) { applyAuth(apiKey) })

    /** PUT /api/accounts/users/me/app-data/<key>/ with the compact JSON [body] (full replace). */
    suspend fun appDataPut(baseUrl: String, apiKey: String, key: String, body: String): AppDataResult =
        appDataResult(
            client.put(appDataUrl(baseUrl, key)) {
                applyAuth(apiKey)
                setBody(io.ktor.http.content.TextContent(body, ContentType.Application.Json))
            },
        )

    /** DELETE /api/accounts/users/me/app-data/<key>/. */
    suspend fun appDataDelete(baseUrl: String, apiKey: String, key: String): AppDataResult =
        appDataResult(client.delete(appDataUrl(baseUrl, key)) { applyAuth(apiKey) })

    /**
     * Profiles > Channel Profiles (Admin only): PATCH /api/accounts/users/<id>/
     * with `{"channel_profiles": [ids]}`. An empty list means All channels.
     * Throws [DispatcharrError.Transport] with the HTTP code and the server's
     * reason on a non-2xx.
     */
    suspend fun patchUserChannelProfiles(baseUrl: String, apiKey: String, userId: Int, ids: List<Int>) {
        val url = "${baseUrl.trimEnd('/')}/api/accounts/users/$userId/"
        val response: HttpResponse = client.patch(url) {
            applyAuth(apiKey)
            contentType(ContentType.Application.Json)
            setBody(JsonObject(mapOf("channel_profiles" to JsonArray(ids.map { JsonPrimitive(it) }))))
        }
        if (!response.status.isSuccess()) {
            val reason = dispatcharrErrorReason(runCatching { response.bodyAsText() }.getOrNull())
            throw DispatcharrError.Transport("Channel Profiles: HTTP ${response.status.value}" + (reason?.let { " ($it)" } ?: ""))
        }
    }

    /**
     * Profiles > Enable API access (Admin only): POST
     * /api/accounts/api-keys/generate/ with `{"user_id": id}` mints a key for
     * that user (a second call overwrites it). Returns the raw key. The key is
     * a credential: never log it. Throws [DispatcharrError.Transport] with the
     * HTTP code and the server's reason on a non-2xx.
     */
    suspend fun generateUserApiKey(baseUrl: String, apiKey: String, userId: Int): String {
        val url = "${baseUrl.trimEnd('/')}/api/accounts/api-keys/generate/"
        val response: HttpResponse = client.post(url) {
            applyAuth(apiKey)
            contentType(ContentType.Application.Json)
            setBody(JsonObject(mapOf("user_id" to JsonPrimitive(userId))))
        }
        val text = runCatching { response.bodyAsText() }.getOrNull()
        if (!response.status.isSuccess()) {
            val reason = dispatcharrErrorReason(text)
            throw DispatcharrError.Transport("Enable API access: HTTP ${response.status.value}" + (reason?.let { " ($it)" } ?: ""))
        }
        val root = runCatching { json.parseToJsonElement(text.orEmpty()) as? JsonObject }.getOrNull()
        fun str(o: JsonObject?, k: String) = (o?.get(k) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        return str(root, "key") ?: str(root, "api_key") ?: str(root?.get("user") as? JsonObject, "api_key")
            ?: throw DispatcharrError.Transport("Enable API access: the server sent no key")
    }

    /**
     * Profiles > Enable API access off (Admin only): POST
     * /api/accounts/api-keys/revoke/ with `{"user_id": id}` clears that
     * user's key. Throws [DispatcharrError.Transport] on a non-2xx.
     */
    suspend fun revokeUserApiKey(baseUrl: String, apiKey: String, userId: Int) {
        val url = "${baseUrl.trimEnd('/')}/api/accounts/api-keys/revoke/"
        val response: HttpResponse = client.post(url) {
            applyAuth(apiKey)
            contentType(ContentType.Application.Json)
            setBody(JsonObject(mapOf("user_id" to JsonPrimitive(userId))))
        }
        if (!response.status.isSuccess()) {
            val reason = dispatcharrErrorReason(runCatching { response.bodyAsText() }.getOrNull())
            throw DispatcharrError.Transport("Revoke API access: HTTP ${response.status.value}" + (reason?.let { " ($it)" } ?: ""))
        }
    }

    data class AccountPermissions(
        val dvrAccess: String?,
        val vodMoviesEnabled: Boolean,
        val vodSeriesEnabled: Boolean,
        val catchupEnabled: Boolean,
    )

    suspend fun fetchAccountPermissions(baseUrl: String, apiKey: String): AccountPermissions? = runCatching {
        val url = "${baseUrl.trimEnd('/')}/api/accounts/users/me/"
        val response = client.get(url) { applyAuth(apiKey) }
        if (!response.status.isSuccess()) return@runCatching null
        val me: MeResponse = response.body()
        val props = me.customProperties
        fun flag(key: String): Boolean =
            (props?.get(key) as? JsonPrimitive)?.booleanOrNull != false
        AccountPermissions(
            dvrAccess = (props?.get("dvr_access") as? JsonPrimitive)?.contentOrNull?.lowercase(),
            vodMoviesEnabled = flag("vod_movies_enabled"),
            vodSeriesEnabled = flag("vod_series_enabled"),
            catchupEnabled = flag("catchup_enabled"),
        )
    }.getOrNull()

    /**
     * The RAW per-user capability snapshot from GET /api/accounts/users/me/.
     *
     * That endpoint is Authenticated (any level) and returns user_level,
     * is_staff, is_superuser, channel_profiles and the FULL custom_properties
     * dict, which is where Dispatcharr keeps the per-user feature flags
     * (dvr_access, vod_movies_enabled, vod_series_enabled, catchup_enabled,
     * allowed_m3u_profile_ids, hide_adult_content, output_profile, ...).
     *
     * Everything is carried through verbatim -- custom_properties as JSON TEXT
     * -- so the app can read a key that did not exist when it was built.
     *
     * Returns null on ANY failure (transport, non-2xx, decode) so the caller
     * KEEPS its last good snapshot and merely flags it stale. Never returns a
     * half-empty snapshot that would look like a demotion.
     *
     * Note: unlike the old [fetchUserLevel] this does NOT promote a sub-admin
     * level via the IsAdmin users-list probe on its own; [probeAdminByUsersList]
     * does that separately so the caller can decide when to spend the request.
     */
    data class AccountSnapshot(
        /** The username the supplied key actually authenticates AS. Compared
         *  against the username saved on the playlist to detect a stored key
         *  left over from a different account (see
         *  PlaylistRepository.probeCapabilitiesUncoalesced). */
        val username: String,
        val userLevel: Int,
        val isStaff: Boolean,
        val isSuperuser: Boolean,
        /** custom_properties, verbatim, as JSON text ("" when absent). */
        val customPropertiesJson: String,
        val channelProfiles: List<Int>,
        /** The Dispatcharr user id (the same-server check's identity, with [username]). */
        val userId: Int = 0,
    )

    /**
     * The account's /me/ facts, or null when the server gives no usable
     * answer. A 401 is NOT folded into null: it is thrown as
     * [DispatcharrError.Unauthorized] so the caller's
     * [DispatcharrAuthBroker.withApiKeyRetry] probes the key once and holds
     * it if the server rejected it. Swallowing it let the DVR tab's 30 s
     * refresh re-run this check with a dead key, one counted failed-key
     * attempt every 30 s that never started the hold (Nothing Phone,
     * 2026-11-10). A key the gate already holds fails the same way, with no
     * request.
     */
    suspend fun fetchAccountSnapshot(baseUrl: String, apiKey: String): AccountSnapshot? = runCatching {
        val url = "${baseUrl.trimEnd('/')}/api/accounts/users/me/"
        val response = client.get(url) { applyAuth(apiKey) }
        if (response.status.value == 401) {
            throw DispatcharrError.Unauthorized(
                "Dispatcharr rejected the api_key for $url (HTTP 401). Admin probably rotated it.",
            )
        }
        if (!response.status.isSuccess()) return@runCatching null
        val me: MeResponse = response.body()
        // A Django superuser / staff account is a functional admin even when
        // its custom user_level is still 0 or 1 (accounts created before
        // Dispatcharr v0.20.0 defaulted user_level). Derivation applies that
        // rule; the snapshot stores the raw flags.
        var level = me.userLevel ?: 0
        if (!me.isStaff && !me.isSuperuser && level < 10) {
            // Servers older than the 2025-06 serializer omit is_staff /
            // is_superuser entirely, so a legacy superuser reads as level 0
            // here. Settle it with a capability probe: /api/accounts/users/ is
            // IsAdmin server-side, so a 2xx proves admin whatever /me/ claims.
            if (probeAdminByUsersList(baseUrl, apiKey)) level = 10
        }
        AccountSnapshot(
            username = me.username,
            userLevel = level,
            isStaff = me.isStaff,
            isSuperuser = me.isSuperuser,
            customPropertiesJson = me.customProperties?.toString().orEmpty(),
            channelProfiles = me.channelProfiles,
            userId = me.id,
        )
    }.orNullKeepingAuthFailures()

    /** /api/accounts/users/ is IsAdmin-gated: a 2xx proves this account is admin. */
    private suspend fun probeAdminByUsersList(baseUrl: String, apiKey: String): Boolean =
        runCatching {
            client.get("${baseUrl.trimEnd('/')}/api/accounts/users/") { applyAuth(apiKey) }
                .status.isSuccess()
        }.getOrDefault(false)

    /**
     * `system_settings.catchup_enabled` from GET /api/core/settings/ (readable
     * at user_level >= 1). Catch-up needs BOTH this and the per-user flag.
     *
     * Null on any failure OR when the key is absent, which leaves the catch-up
     * capability Unknown rather than denying it -- an unreadable settings
     * endpoint must never take catch-up away from a user who has it.
     */
    suspend fun fetchSystemCatchupEnabled(baseUrl: String, apiKey: String): Boolean? = runCatching {
        val url = "${baseUrl.trimEnd('/')}/api/core/settings/"
        val response = client.get(url) { applyAuth(apiKey) }
        if (!response.status.isSuccess()) return@runCatching null
        val root: JsonElement = response.body()
        // MEASURED against Dispatcharr 0.31.0 (2026-09-15): the endpoint answers
        // with a flat ARRAY of setting-GROUP rows, {id, key, name, value}, where
        // value is the group's object. The flag lives at
        //   [{ "key": "system_settings", "value": { "catchup_enabled": true } }]
        // Older shapes (a plain object, or one row per setting) are still
        // accepted. Anything unrecognized stays null = Unknown, never a denial.
        fun boolOf(element: JsonElement?): Boolean? = (element as? JsonPrimitive)?.let { v ->
            v.booleanOrNull ?: when (v.contentOrNull?.lowercase()) {
                "true", "1" -> true
                "false", "0" -> false
                else -> null
            }
        }
        fun fromObject(obj: JsonObject?): Boolean? = boolOf(obj?.get("catchup_enabled"))
        fun fromRow(row: JsonObject): Boolean? {
            val key = (row["key"] as? JsonPrimitive)?.contentOrNull
            // One row per setting: {"key":"catchup_enabled","value":true|"true"}.
            if (key == "catchup_enabled") return boolOf(row["value"])
            // One row per GROUP: the flag sits inside the group's value object.
            return fromObject(row["value"] as? JsonObject)
        }
        when (root) {
            is JsonObject ->
                fromObject(root["system_settings"] as? JsonObject) ?: fromObject(root)
            is JsonArray -> {
                val rows = root.mapNotNull { it as? JsonObject }
                // Prefer the canonical group, then any row that carries the flag.
                rows.firstOrNull { (it["key"] as? JsonPrimitive)?.contentOrNull == "system_settings" }
                    ?.let { fromRow(it) }
                    ?: rows.firstNotNullOfOrNull { fromRow(it) }
            }
            else -> null
        }
    }.getOrNull()

    // Cast audio, 2026-09-13: the /api/core/outputprofiles/ fetch and the
    // stereo-AAC pick that lived here are GONE. Cast sessions ingest the
    // plain stream and AC-3 / E-AC-3 passes through to the receiver, so no
    // server-side output profile is ever requested.

    /**
     * Turn a 401 / 403 on a DVR WRITE into copy the user can act on. Those
     * endpoints are IsAdminOrDVRManager, so a refusal means either the account
     * lacks DVR manage access or a per-user allowed_networks policy blocked the
     * request. Null for any other status, so the caller keeps its own message.
     * These errors are surfaced, never swallowed.
     */
    private fun dvrPermissionMessage(status: Int): String? = when (status) {
        403 -> "Your Dispatcharr account can view recordings but not manage them. " +
            "Ask your server administrator for DVR manage access."
        401 -> "Dispatcharr rejected this request as unauthorized. " +
            "Your session or API key may have expired."
        else -> null
    }

    /**
     * Permission gate for a DVR WRITE response. A 403 here is a capability
     * refusal, not a stale api_key, so it becomes [DispatcharrError.Forbidden]
     * (which the auth broker does NOT rebootstrap-and-replay) and the caller
     * self-corrects by re-probing users/me. A 401 still falls through to
     * [unauthorizedCheck] so a genuinely rotated key is recovered as before.
     */
    private fun dvrWriteForbiddenCheck(response: HttpResponse) {
        if (response.status.value == 403) {
            throw DispatcharrError.Forbidden(
                dvrPermissionMessage(403)!!,
                capabilityHint = "CanManageDvr",
            )
        }
    }

    /** Server version from /api/core/version/, or null when unreachable. */
    suspend fun fetchServerVersion(baseUrl: String, apiKey: String): String? =
        runCatching { verifyConnection(baseUrl, apiKey).version }.getOrNull()

    /**
     * The account's assigned channel profile ids, or null when the server
     * gives no usable answer. A 401 is thrown as [DispatcharrError.Unauthorized]
     * (see [fetchAccountSnapshot]) so a caller inside
     * [DispatcharrAuthBroker.withApiKeyRetry] re-signs in or holds the key.
     */
    suspend fun fetchCurrentUserProfileIds(baseUrl: String, apiKey: String): List<Int>? = runCatching {
        val url = "${baseUrl.trimEnd('/')}/api/accounts/users/me/"
        val response = client.get(url) { applyAuth(apiKey) }
        if (response.status.value == 401) {
            throw DispatcharrError.Unauthorized(
                "Dispatcharr rejected the api_key for $url (HTTP 401). Admin probably rotated it.",
            )
        }
        if (!response.status.isSuccess()) return@runCatching null
        val me: MeResponse = response.body()
        me.channelProfiles
    }.orNullKeepingAuthFailures()

    /**
     * Default User-Agent for every Dispatcharr API call. Mirrors iOS
     * DeviceInfo.defaultUserAgent format so the Dispatcharr admin Stats
     * panel can attribute traffic to AerioTV alongside the iOS app:
     *
     *     AerioTV/<versionName> (Android; <Build.MODEL>)
     *
     * Example: `AerioTV/0.1.0 (Android; Pixel 8 Pro)`. Device nickname
     * customisation lands when the Android Appearance / Device-name UI
     * ships (iOS deviceNickname pref equivalent).
     */
    private val dispatcharrUserAgent: String get() = dispatcharrDefaultUserAgent

    /**
     * Per-HOST User-Agent override (Apple `ServerConnection.customUserAgent`).
     * Same shape and lifecycle as [hostAuthModes]: keyed by host so a server's
     * LAN and WAN routes both resolve, seeded from the persisted playlist row
     * by [seedUserAgent] at the one base-URL choke point every Dispatcharr
     * call goes through, and empty by default so the app default applies.
     */
    private val hostUserAgents = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * Prime [hostUserAgents] for both of a playlist's routes. A blank stored
     * value REMOVES the override rather than storing an empty header, so
     * clearing the field in Edit Playlist restores the default immediately.
     */
    fun seedUserAgent(playlist: com.aeriotv.android.core.data.db.entity.PlaylistEntity) {
        val ua = sanitizeUserAgent(playlist.customUserAgent)
        listOfNotNull(playlist.urlString, playlist.lanUrlString).forEach { raw ->
            runCatching { Url(raw).host }.getOrNull()?.let { host ->
                if (ua == null) hostUserAgents.remove(host) else hostUserAgents[host] = ua
            }
        }
    }

    /**
     * Keep only printable ASCII: an okhttp/ktor header value carrying a stray
     * newline or a non-Latin-1 character throws, and a user typing into a text
     * field can produce either. Null when nothing usable is left.
     */
    private fun sanitizeUserAgent(raw: String): String? =
        raw.trim().filter { it.code in 0x20..0x7E }.trim().takeIf { it.isNotEmpty() }

    /** The User-Agent for [host], falling back to the app default. */
    private fun userAgentForHost(host: String): String =
        hostUserAgents[host] ?: dispatcharrUserAgent

    /** The User-Agent for a raw base URL (the pre-auth login / token calls). */
    private fun userAgentForUrl(raw: String): String =
        runCatching { Url(raw).host }.getOrNull()?.let { userAgentForHost(it) }
            ?: dispatcharrUserAgent

    /**
     * GET /api/core/version/ - cheapest endpoint to verify connectivity + auth.
     * Returns the server version on success; surfaces HTTP status in the exception
     * message on failure so the UI can show a useful diagnostic.
     */
    suspend fun verifyConnection(baseUrl: String, apiKey: String): VersionResponse {
        val url = "${baseUrl.trimEnd('/')}/api/core/version/"
        // An explicit key check: runs even for a key the gate holds as
        // rejected (the user may have fixed it on the server), and a pass
        // clears that state.
        val response: HttpResponse = client.get(url) { applyAuth(apiKey); attributes.put(BypassKeyGate, true) }
        unauthorizedCheck(response, url)
        if (!response.status.isSuccess()) {
            throw DispatcharrError.Transport("Connection check failed: HTTP ${response.status.value} ${response.status.description}")
        }
        DispatcharrRequestGate.clearKey(apiKey)
        return response.body()
    }

    /** Outcome of [probeApiKey]. */
    sealed interface KeyProbe {
        /** The key authenticated under [mode]. */
        data class Accepted(val mode: String) : KeyProbe
        /** Dispatcharr itself said the key is invalid, or every header shape got 401/403. */
        data object Rejected : KeyProbe
        /** No answer that proves anything (network error, 5xx). */
        data object Unknown : KeyProbe
    }

    /**
     * Is [apiKey] itself good? /api/core/version/ is AllowAny on Dispatcharr,
     * but an INVALID key is still authenticated and refused there (401
     * "Invalid API key"), while a missing key passes. So a 2xx proves the
     * key (or its header shape), and a 401 whose body names the invalid key
     * proves rejection on the first request: no second and third shape, each
     * of which would count against the server's failed-key budget.
     * Header-shape fallbacks (X-API-Key alone, Bearer) run only when the
     * 401 does not come from Dispatcharr's key check (a reverse proxy).
     * A 429 propagates as [DispatcharrError.RateLimited].
     */
    suspend fun probeApiKey(baseUrl: String, apiKey: String): KeyProbe =
        // Every caller that hit a 401 with this key at the same moment (the
        // channel refresh, the guide, On Demand lanes, a poll) shares ONE
        // probe; each would otherwise spend its own counted failures.
        keyProbes.run(DispatcharrRequestGate.serverKey(baseUrl) + "|" + DispatcharrRequestGate.keyHash(apiKey)) {
            probeApiKeyUnshared(baseUrl, apiKey)
        }

    private val keyProbes = SingleFlight<String, KeyProbe>()

    private suspend fun probeApiKeyUnshared(baseUrl: String, apiKey: String): KeyProbe {
        val url = "${baseUrl.trimEnd('/')}/api/core/version/"
        var sawAuthFailure = false
        for (mode in listOf(AUTH_MODE_BOTH, AUTH_MODE_XAPIKEY, AUTH_MODE_BEARER)) {
            val response: HttpResponse = try {
                client.get(url) { applyAuth(apiKey, mode) }
            } catch (r: DispatcharrError.RateLimited) {
                throw r
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (t: Throwable) {
                return KeyProbe.Unknown
            }
            val code = response.status.value
            if (response.status.isSuccess()) {
                runCatching { Url(baseUrl).host }.getOrNull()?.let { hostAuthModes[it] = mode }
                return KeyProbe.Accepted(mode)
            }
            if (code != 401 && code != 403) return KeyProbe.Unknown
            sawAuthFailure = true
            val body = runCatching { response.bodyAsText() }.getOrNull().orEmpty()
            if (isDispatcharrInvalidKeyBody(body)) return KeyProbe.Rejected
        }
        return if (sawAuthFailure) KeyProbe.Rejected else KeyProbe.Unknown
    }

    /**
     * GET /api/channels/channels/ - all channels for the API-key's user.
     * Per iOS comment (line 1303): omitting the `page` query param disables
     * pagination on Dispatcharr's ChannelViewSet, returning a flat JSON array.
     */
    /** Off-main hop (Onn boxes 2026-09-02): the JSON decode of this response ran on the caller's
     *  dispatcher, i.e. the main thread when called from a ViewModel scope, and starved input on slow boxes. */
    suspend fun listChannels(baseUrl: String, apiKey: String): List<DispatcharrChannel> =
        withContext(Dispatchers.IO) { listChannelsImpl(baseUrl, apiKey) }

    private suspend fun listChannelsImpl(baseUrl: String, apiKey: String): List<DispatcharrChannel> =
        fetchListOrResults("${baseUrl.trimEnd('/')}/api/channels/channels/", apiKey)

    /** GET /api/channels/groups/ - channel group names and IDs. */
    /** Off-main hop (Onn boxes 2026-09-02): the JSON decode of this response ran on the caller's
     *  dispatcher, i.e. the main thread when called from a ViewModel scope, and starved input on slow boxes. */
    suspend fun listGroups(baseUrl: String, apiKey: String): List<DispatcharrGroup> =
        withContext(Dispatchers.IO) { listGroupsImpl(baseUrl, apiKey) }

    private suspend fun listGroupsImpl(baseUrl: String, apiKey: String): List<DispatcharrGroup> =
        fetchListOrResults("${baseUrl.trimEnd('/')}/api/channels/groups/", apiKey)

    /**
     * GET /api/channels/profiles/ - Dispatcharr "channel profiles": named,
     * admin-curated subsets of channels (e.g. "Plex", "Emby"). Each profile
     * object carries the full list of member channel ids under `channels`.
     *
     * Dispatcharr DOES assign Channel Profiles per account (non-admin accounts
     * return them under /api/accounts/users/me/ `channel_profiles`; see
     * [fetchCurrentUserProfileIds]); admins typically have none. AerioTV applies
     * BOTH: the account's assigned profiles (child-safety, FAIL-CLOSED) AND an
     * optional user-chosen profile per playlist (Settings -> Edit Playlist ->
     * Channel Profile, fail-open). This endpoint backs the user-chosen picker;
     * membership is resolved per-id via [listProfiles] (fail-open, manual pick)
     * and [fetchChannelProfileChannelIds] (fail-closed, account filter).
     */
    suspend fun listProfiles(baseUrl: String, apiKey: String): List<DispatcharrProfile> =
        fetchListOrResults("${baseUrl.trimEnd('/')}/api/channels/profiles/", apiKey)

    /**
     * Child-safety FAIL-CLOSED variant of profile-membership resolution. GET
     * /api/channels/profiles/<id>/ and return its `channels` (enabled channel
     * ids). Unlike [listProfiles] (fail-OPEN at its manual-pick call site), this
     * THROWS on any transport/decode error so the account-profile filter caller
     * can let the whole channel load fail rather than leak the full list.
     * Reuses [DispatcharrProfile] (tolerates a missing `channels`). iOS 3eb4ae3d8.
     */
    suspend fun fetchChannelProfileChannelIds(baseUrl: String, apiKey: String, profileId: Int): List<Int> {
        val url = "${baseUrl.trimEnd('/')}/api/channels/profiles/$profileId/"
        val response: HttpResponse = client.get(url) { applyAuth(apiKey) }
        unauthorizedCheck(response, url)
        if (!response.status.isSuccess()) {
            throw DispatcharrError.Transport(
                "Couldn't read channel profile $profileId: HTTP ${response.status.value}",
            )
        }
        return try {
            response.body<DispatcharrProfile>().channels
        } catch (e: SerializationException) {
            throw DispatcharrError.UnexpectedResponse(
                "Server returned an unexpected channel-profile shape for id $profileId.",
            )
        }
    }

    /**
     * GET /api/epg/epgdata/ - EPGData records (one per ingested XMLTV guide
     * channel). Used to resolve a channel's `epg_data_id` FK to the EPGData's
     * `tvg_id`, which is the key /api/epg/grid/ programmes are bucketed under.
     * A channel's own tvg_id (from the M3U/stream) routinely differs from the
     * matched EPGData's tvg_id (e.g. channel "NPO3.nl" -> EPGData
     * "NPO3(NPO3).nl"), so matching the grid by the channel's raw tvg_id misses
     * every channel that Dispatcharr auto-mapped on the server. Resolving this
     * FK is how Dispatcharr's own guide attaches EPG.
     */
    /** Off-main hop (Onn boxes 2026-09-02): the JSON decode of this response ran on the caller's
     *  dispatcher, i.e. the main thread when called from a ViewModel scope, and starved input on slow boxes. */
    suspend fun listEpgData(baseUrl: String, apiKey: String): List<DispatcharrEpgData> =
        withContext(Dispatchers.IO) { listEpgDataImpl(baseUrl, apiKey) }

    private suspend fun listEpgDataImpl(baseUrl: String, apiKey: String): List<DispatcharrEpgData> =
        fetchListOrResults("${baseUrl.trimEnd('/')}/api/epg/epgdata/", apiKey)

    /**
     * GET /api/epg/sources/ - the EPG sources configured on the Dispatcharr
     * server (list permission is IsStandardUser, so any API key works). Used
     * for catch-up depth: Dispatcharr's own grid only retains a couple of
     * days of history, but the upstream XMLTV feeds it ingests usually carry
     * a much deeper past window, so the app fetches those URLs directly.
     */
    /** Off-main hop (Onn boxes 2026-09-02): the JSON decode of this response ran on the caller's
     *  dispatcher, i.e. the main thread when called from a ViewModel scope, and starved input on slow boxes. */
    suspend fun listEpgSources(baseUrl: String, apiKey: String): List<DispatcharrEpgSource> =
        withContext(Dispatchers.IO) { listEpgSourcesImpl(baseUrl, apiKey) }

    private suspend fun listEpgSourcesImpl(baseUrl: String, apiKey: String): List<DispatcharrEpgSource> =
        fetchListOrResults("${baseUrl.trimEnd('/')}/api/epg/sources/", apiKey)

    /**
     * GET /api/epg/grid/ - bulk EPG window covering roughly -1h to +24h. iOS uses
     * this as the universal EPG source for Dispatcharr-backed playlists; the
     * `/output/epg` XMLTV path is gated by Dispatcharr 0.23+ LAN-only policy and
     * mostly redundant when this endpoint is available (EPGGuideView.swift:641-660).
     *
     * Response shape:
     *   {"data": [{id, start_time (ISO 8601 UTC), end_time, title, sub_title,
     *              description, tvg_id, season, episode, is_new, is_live, ...}, ...]}
     *
     * `<category>` is intentionally stripped from this bulk endpoint for perf;
     * categories are lazy-loaded per programme via /api/epg/programs/<id>/ when the
     * user opens ProgramInfoView (Phase 6+ in the Android port).
     */
    /**
     * GET /api/epg/programs/<id>/, rich detail (categories, rating, etc.)
     * for one program. Mirrors iOS DispatcharrAPI.getProgramDetail
     * (StreamingAPIs.swift line 1456). `/api/epg/grid/` deliberately strips
     * the `<category>` payload for perf, so AerioTV calls this endpoint
     * lazily when the user opens the Program Info sheet.
     */
    suspend fun getProgramDetail(baseUrl: String, apiKey: String, programId: Int): DispatcharrProgramDetail {
        val url = "${baseUrl.trimEnd('/')}/api/epg/programs/$programId/"
        val response: HttpResponse = client.get(url) { applyAuth(apiKey) }
        unauthorizedCheck(response, url)
        if (response.status.value == 404) {
            throw DispatcharrError.NotFound("Program detail failed: HTTP 404")
        }
        if (!response.status.isSuccess()) {
            throw DispatcharrError.Transport("Program detail failed: HTTP ${response.status.value}")
        }
        return response.body()
    }

    /**
     * GET /api/epg/programs/search/?airing_at=<now>&fields=id,custom_properties
     * -- every programme airing right now, categories included, in one paged
     * request (DRF PageNumberPagination, page_size max 500). Replaces one
     * /api/epg/programs/<id>/ call per now-airing programme. Returns null
     * when the server has no search action (HTTP 404/405, older builds) so
     * the caller can fall back to the per-id detail call. Pages are walked by
     * `page=N` rather than following `next`, which carries the server's own
     * view of its host and scheme (wrong behind a reverse proxy).
     */
    suspend fun getNowAiringCategories(
        baseUrl: String,
        apiKey: String,
        airingAtIso: String,
        maxPages: Int = 20,
    ): NowAiringSearchResult? = withContext(Dispatchers.IO) {
        val all = HashMap<Int, String>()
        var page = 1
        var requests = 0
        val at = java.net.URLEncoder.encode(airingAtIso, "UTF-8")
        while (page <= maxPages) {
            val url = "${baseUrl.trimEnd('/')}/api/epg/programs/search/" +
                "?airing_at=$at&fields=id,custom_properties&page_size=500&page=$page"
            val response: HttpResponse = client.get(url) { applyAuth(apiKey) }
            requests += 1
            unauthorizedCheck(response, url)
            val code = response.status.value
            if (code == 404 && page == 1 || code == 405) return@withContext null
            if (!response.status.isSuccess()) {
                if (all.isEmpty()) throw DispatcharrError.Transport("Now-airing search failed: HTTP $code")
                break
            }
            val parsed = NowAiringSearchParser.parse(response.bodyAsText())
            all.putAll(parsed.categories)
            if (!parsed.hasNext) break
            page += 1
        }
        NowAiringSearchResult(all, requests)
    }

    /**
     * GET /api/epg/programs/?tvg_id=<id> -- every programme (past AND future)
     * for one EPG feed, NOT bounded to the live now-window the way the cached
     * grid is. Mirrors iOS getUpcomingPrograms' tvg_id query
     * (StreamingAPIs.swift line 1818). Used to resolve a genre for a COMPLETED
     * DVR recording whose programme already rolled out of the on-disk EPG
     * window: the recording carries no programme id, but it does carry the
     * channel's tvg-id + air window, so we list the feed and overlap-match.
     *
     * Pagination matters here. The endpoint is a DRF ListAPIView ordered by
     * start_time ascending, so a busy channel's multi-day XMLTV feed runs to
     * hundreds of rows and the FIRST page is the OLDEST programmes. A single
     * 50-row page anchored at the feed start therefore routinely fails to
     * reach a recently-completed programme (1-3 days ago), which is exactly
     * how the completed-recording genre pills came up blank on-device. We
     * follow the DRF `next` cursor up to [maxPages] so the recording's window
     * is reachable regardless of where it falls in the ordering. Accepts both
     * the DRF `{results:[...]}` envelope and a flat array (older builds).
     *
     * Note the bulk list serializer strips `<category>` for perf the same way
     * the grid does, so the per-programme `categories` array is usually null
     * on these rows; the caller resolves the genre via the per-id detail
     * endpoint (`getProgramDetail`) using each row's `programIdInt`.
     */
    /** Off-main hop (Onn boxes 2026-09-02): the JSON decode of this response ran on the caller's
     *  dispatcher, i.e. the main thread when called from a ViewModel scope, and starved input on slow boxes. */
    suspend fun getProgramsByTvgId(
        baseUrl: String,
        apiKey: String,
        tvgId: String,
        pageSize: Int = 200,
        maxPages: Int = 8,
    ): List<DispatcharrEpgEntry> =
        withContext(Dispatchers.IO) { getProgramsByTvgIdImpl(baseUrl, apiKey, tvgId, pageSize, maxPages) }

    private suspend fun getProgramsByTvgIdImpl(
        baseUrl: String,
        apiKey: String,
        tvgId: String,
        pageSize: Int = 200,
        maxPages: Int = 8,
    ): List<DispatcharrEpgEntry> {
        val encoded = java.net.URLEncoder.encode(tvgId, "UTF-8")
        val all = mutableListOf<DispatcharrEpgEntry>()
        var nextUrl: String? =
            "${baseUrl.trimEnd('/')}/api/epg/programs/?tvg_id=$encoded&page_size=$pageSize"
        var pagesLeft = maxPages
        while (nextUrl != null && pagesLeft > 0) {
            pagesLeft -= 1
            val response: HttpResponse = client.get(nextUrl) { applyAuth(apiKey) }
            unauthorizedCheck(response, nextUrl)
            if (!response.status.isSuccess()) {
                if (all.isEmpty()) {
                    throw DispatcharrError.Transport("Programs-by-tvg-id failed: HTTP ${response.status.value}")
                }
                break
            }
            val raw: JsonElement = response.body()
            when {
                raw is JsonArray -> {
                    // Flat array = no pagination; absorb + done.
                    raw.forEach { all.add(json.decodeFromJsonElement(serializer<DispatcharrEpgEntry>(), it)) }
                    nextUrl = null
                }
                raw is JsonObject -> {
                    val rows = (raw["results"] as? JsonArray) ?: JsonArray(emptyList())
                    rows.forEach { all.add(json.decodeFromJsonElement(serializer<DispatcharrEpgEntry>(), it)) }
                    nextUrl = (raw["next"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                }
                else -> nextUrl = null
            }
        }
        return all
    }

    /** Off-main hop (Onn boxes 2026-09-02): the JSON decode of this response ran on the caller's
     *  dispatcher, i.e. the main thread when called from a ViewModel scope, and starved input on slow boxes. */
    suspend fun getEpgGrid(
        baseUrl: String,
        apiKey: String,
        startMillis: Long? = null,
        endMillis: Long? = null,
    ): List<DispatcharrEpgEntry> =
        withContext(Dispatchers.IO) { getEpgGridImpl(baseUrl, apiKey, startMillis, endMillis) }

    private suspend fun getEpgGridImpl(
        baseUrl: String,
        apiKey: String,
        startMillis: Long?,
        endMillis: Long?,
    ): List<DispatcharrEpgEntry> {
        // Dispatcharr 0.30 (PR #1643): `start` / `end` select an absolute ISO
        // 8601 window; older servers ignore them and answer -1h..+24h.
        val query = buildList {
            startMillis?.let { add("start=" + java.time.Instant.ofEpochMilli(it).toString()) }
            endMillis?.let { add("end=" + java.time.Instant.ofEpochMilli(it).toString()) }
        }.joinToString("&")
        val url = "${baseUrl.trimEnd('/')}/api/epg/grid/" + if (query.isEmpty()) "" else "?$query"
        val response: HttpResponse = client.get(url) { applyAuth(apiKey) }
        unauthorizedCheck(response, url)
        if (!response.status.isSuccess()) {
            throw DispatcharrError.Transport("EPG grid failed: HTTP ${response.status.value} ${response.status.description}")
        }
        val wrapper: EpgGridResponse = response.body()
        return wrapper.data
    }

    /**
     * iOS parity (StreamingAPIs.swift:1358 `getCurrentPrograms`). Fallback
     * for older Dispatcharr deployments that don't have `/api/epg/grid/`
     * (the grid endpoint shipped in v0.7.x): POSTs an empty body to
     * `/api/epg/current-programs/` to get every channel's currently-airing
     * programme in one shot. Used by [PlaylistRepository.loadEpg]'s
     * Dispatcharr branch when the bulk grid request throws.
     *
     * The endpoint accepts ONLY POST -- a GET returns 405 -- and accepts
     * either an empty body (= all channels) or `{"channel_uuids":[...]}`
     * to filter by UUID. We always send empty since the caller wants every
     * channel for the rail / guide paint.
     */
    /** Off-main hop (Onn boxes 2026-09-02): the JSON decode of this response ran on the caller's
     *  dispatcher, i.e. the main thread when called from a ViewModel scope, and starved input on slow boxes. */
    suspend fun getCurrentPrograms(baseUrl: String, apiKey: String): List<DispatcharrEpgEntry> =
        withContext(Dispatchers.IO) { getCurrentProgramsImpl(baseUrl, apiKey) }

    private suspend fun getCurrentProgramsImpl(baseUrl: String, apiKey: String): List<DispatcharrEpgEntry> {
        val url = "${baseUrl.trimEnd('/')}/api/epg/current-programs/"
        val response: HttpResponse = client.post(url) {
            applyAuth(apiKey)
            contentType(ContentType.Application.Json)
            setBody("{}")
        }
        unauthorizedCheck(response, url)
        if (!response.status.isSuccess()) {
            throw DispatcharrError.Transport(
                "Current programs failed: HTTP ${response.status.value} ${response.status.description}",
            )
        }
        // The endpoint emits either a flat JSON array or a DRF-wrapped
        // `{count, next, previous, results}` envelope depending on
        // Dispatcharr version. fetchListOrResults handles both shapes.
        return fetchListOrResultsPost(url, apiKey, "{}")
    }

    /**
     * iOS parity (StreamingAPIs.swift:1627 `getBulkUpcomingPrograms`).
     * Paginated fetch over `/api/epg/programs/` for the full
     * future-airings list -- one ~5 round-trip batch instead of the
     * 40+ per-channel requests an upcoming-only walk would require.
     *
     * Pages are 1000 entries by default; bails out at [maxPages] so a
     * misconfigured server with millions of EPG rows can't hang the cold
     * launch. A non-DRF flat-array response short-circuits the pagination
     * (older Dispatcharr) and returns the first batch as-is.
     */
    /** Off-main hop (Onn boxes 2026-09-02): the JSON decode of this response ran on the caller's
     *  dispatcher, i.e. the main thread when called from a ViewModel scope, and starved input on slow boxes. */
    suspend fun getBulkUpcomingPrograms(
        baseUrl: String,
        apiKey: String,
        maxPages: Int = 10,
    ): List<DispatcharrEpgEntry> =
        withContext(Dispatchers.IO) { getBulkUpcomingProgramsImpl(baseUrl, apiKey, maxPages) }

    private suspend fun getBulkUpcomingProgramsImpl(
        baseUrl: String,
        apiKey: String,
        maxPages: Int = 10,
    ): List<DispatcharrEpgEntry> {
        val all = mutableListOf<DispatcharrEpgEntry>()
        var nextUrl: String? = "${baseUrl.trimEnd('/')}/api/epg/programs/?page_size=1000"
        var pagesLeft = maxPages
        while (nextUrl != null && pagesLeft > 0) {
            pagesLeft -= 1
            val response: HttpResponse = client.get(nextUrl) { applyAuth(apiKey) }
            unauthorizedCheck(response, nextUrl)
            if (!response.status.isSuccess()) break
            val raw: JsonElement = response.body()
            when {
                raw is JsonArray -> {
                    // Flat array = no pagination; absorb + done.
                    raw.forEach { all.add(json.decodeFromJsonElement(serializer<DispatcharrEpgEntry>(), it)) }
                    nextUrl = null
                }
                raw is JsonObject -> {
                    val results = (raw["results"] as? JsonArray) ?: return all
                    results.forEach { all.add(json.decodeFromJsonElement(serializer<DispatcharrEpgEntry>(), it)) }
                    nextUrl = (raw["next"] as? JsonPrimitive)?.contentOrNull
                }
                else -> nextUrl = null
            }
        }
        return all
    }

    /**
     * Tiny variant of [fetchListOrResults] that POSTs the given JSON body
     * (the current-programs endpoint is POST-only). Honours the same
     * flat-array-or-DRF-wrapped acceptance pattern.
     */
    private suspend inline fun <reified T> fetchListOrResultsPost(
        url: String,
        apiKey: String,
        body: String,
    ): List<T> {
        val response: HttpResponse = client.post(url) {
            applyAuth(apiKey)
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        unauthorizedCheck(response, url)
        if (!response.status.isSuccess()) {
            throw DispatcharrError.Transport(
                "HTTP ${response.status.value} ${response.status.description} from $url",
            )
        }
        val raw: JsonElement = response.body()
        val array: JsonArray = when {
            raw is JsonArray -> raw
            raw is JsonObject && raw["results"] is JsonArray -> raw["results"]!!.jsonArray
            else -> throw DispatcharrError.UnexpectedResponse(
                "Unexpected response shape from $url: ${raw::class.simpleName}",
            )
        }
        // POSTing to a DRF `next` cursor is version-dependent behavior, so this
        // variant deliberately does NOT walk pages -- but if the server ever
        // paginates a POST list, say so instead of silently truncating.
        val next = (raw as? JsonObject)?.get("next")
        if (next is JsonPrimitive && next !is JsonNull) {
            android.util.Log.w(
                "DispatcharrClient",
                "$url: POST response is paginated (next cursor present); only page 1 was read",
            )
        }
        return array.map { json.decodeFromJsonElement(serializer<T>(), it) }
    }

    /**
     * User report "only ~40 channels load": the old body accepted the DRF
     * envelope but kept page 1's `results` and never read `next`, so any
     * deployment where ChannelViewSet paginates WITHOUT the `page` query
     * param (DRF global PAGE_SIZE, hardened builds) silently truncated
     * channels / groups / epgdata to the first page and reported success.
     * Walk the cursor chain instead: a flat array (stock Dispatcharr) is
     * one round-trip exactly as before; an envelope accumulates every page.
     * Each `next` cursor is pinned to the original host -- same SSRF guard
     * as the VOD page walk (audit task #42) -- and the walk is capped so a
     * server echoing a cyclic cursor can't loop us forever.
     */
    private suspend inline fun <reified T> fetchListOrResults(
        url: String,
        apiKey: String,
    ): List<T> {
        val trustedHost = runCatching { java.net.URI(url).host }.getOrNull()
        val out = ArrayList<T>()
        var reportedCount = -1
        var nextUrl: String? = url
        var pagesLeft = MAX_LIST_PAGES
        while (nextUrl != null && pagesLeft > 0) {
            pagesLeft -= 1
            val pageUrl: String = nextUrl
            val response: HttpResponse = client.get(pageUrl) { applyAuth(apiKey) }
            unauthorizedCheck(response, pageUrl)
            if (!response.status.isSuccess()) {
                throw DispatcharrError.Transport("HTTP ${response.status.value} ${response.status.description} from $pageUrl")
            }
            val raw: JsonElement = response.body()
            nextUrl = when {
                raw is JsonArray -> {
                    raw.forEach { out.add(json.decodeFromJsonElement(serializer<T>(), it)) }
                    null
                }
                raw is JsonObject && raw["results"] is JsonArray -> {
                    raw["results"]!!.jsonArray.forEach {
                        out.add(json.decodeFromJsonElement(serializer<T>(), it))
                    }
                    reportedCount = (raw["count"] as? JsonPrimitive)?.intOrNull ?: reportedCount
                    (raw["next"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
                        ?.takeIf { cursor ->
                            val cursorHost = runCatching { java.net.URI(cursor).host }.getOrNull()
                            cursorHost != null && trustedHost != null &&
                                cursorHost.equals(trustedHost, ignoreCase = true)
                        }
                }
                else -> throw DispatcharrError.UnexpectedResponse("Unexpected response shape from $pageUrl: ${raw::class.simpleName}")
            }
        }
        if (nextUrl != null) {
            // No silent caps: say exactly what was dropped and why.
            android.util.Log.w(
                "DispatcharrClient",
                "$url: stopped after $MAX_LIST_PAGES pages with a next cursor still pending; kept ${out.size} rows",
            )
        }
        if (reportedCount >= 0) {
            android.util.Log.i(
                "DispatcharrClient",
                "$url: paginated envelope, server count=$reportedCount, fetched=${out.size}",
            )
        }
        return out
    }

    /**
     * Promote any 401/403 from an api_key-authenticated call to
     * [DispatcharrError.Unauthorized] so the AuthBroker's retry helper can
     * recognise the case where an admin rotated the user's api_key and
     * trigger silent rebootstrap. Used by every applyAuth() call site.
     */
    private fun unauthorizedCheck(response: HttpResponse, url: String) {
        val code = response.status.value
        if (code == 401 || code == 403) {
            throw DispatcharrError.Unauthorized(
                "Dispatcharr rejected the api_key for $url (HTTP $code). " +
                    "Admin probably rotated it.",
            )
        }
    }

    private inline fun <reified T> serializer(): kotlinx.serialization.KSerializer<T> =
        kotlinx.serialization.serializer()

    private fun io.ktor.client.request.HttpRequestBuilder.applyAuth(apiKey: String) {
        applyAuth(apiKey, hostAuthModes[url.host] ?: AUTH_MODE_BOTH)
    }

    private fun io.ktor.client.request.HttpRequestBuilder.applyAuth(apiKey: String, mode: String) {
        accept(ContentType.Application.Json)
        when (mode) {
            AUTH_MODE_XAPIKEY -> header("X-API-Key", apiKey)
            AUTH_MODE_BEARER -> header("Authorization", "Bearer $apiKey")
            else -> {
                header("X-API-Key", apiKey)
                header("Authorization", "ApiKey $apiKey")
            }
        }
        header("User-Agent", userAgentForHost(url.host))
    }

    /**
     * Task #49 (iOS DispatcharrAuthHeaderMode parity): per-HOST auth header
     * shape, defaulting to the legacy dual shape every Dispatcharr build
     * accepts directly. Keyed by host (not full base URL) so a server's LAN
     * and WAN routes each resolve; seeded from the persisted
     * PlaylistEntity.dispatcharrAuthMode by [seedAuthMode] and refreshed by
     * [detectAuthMode] when a 401 turns out to be a header-shape rejection
     * (reverse proxies that strip or reject `Authorization: ApiKey`).
     */
    private val hostAuthModes = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Prime [hostAuthModes] for both of a playlist's routes. No-op for the
     *  empty/legacy mode (the map default already behaves that way). */
    fun seedAuthMode(playlist: com.aeriotv.android.core.data.db.entity.PlaylistEntity) {
        val mode = playlist.dispatcharrAuthMode.takeIf { it.isNotBlank() } ?: return
        listOfNotNull(playlist.urlString, playlist.lanUrlString).forEach { raw ->
            runCatching { Url(raw).host }.getOrNull()?.let { hostAuthModes[it] = mode }
        }
    }

    /**
     * Probe /api/core/version/ under each auth header shape and return the
     * first one the server accepts, recording it in [hostAuthModes]. iOS
     * verifyConnection's v1.6.20 mode iteration (StreamingAPIs.swift:1327):
     * dual shape first (historical default), then X-API-Key alone, then
     * Bearer. Returns null when no shape authenticates (the key itself is
     * bad) or the server is unreachable.
     */
    /**
     * The held-key re-check (DispatcharrKeyRecheck): EXACTLY one request,
     * /api/core/version/ with [apiKey] in the host's recorded header shape,
     * past the rejected-key gate. 2xx = Accepted, 401/403 = Rejected,
     * anything else (network, 5xx, a 429, which also pauses the server) =
     * Unknown.
     */
    suspend fun probeApiKeyOnce(baseUrl: String, apiKey: String): KeyProbe {
        val url = "${baseUrl.trimEnd('/')}/api/core/version/"
        val mode = runCatching { hostAuthModes[Url(baseUrl).host] }.getOrNull() ?: AUTH_MODE_BOTH
        return try {
            val response = client.get(url) { applyAuth(apiKey, mode); attributes.put(BypassKeyGate, true) }
            when (response.status.value) {
                in 200..299 -> KeyProbe.Accepted(mode)
                401, 403 -> KeyProbe.Rejected
                else -> KeyProbe.Unknown
            }
        } catch (c: kotlinx.coroutines.CancellationException) {
            throw c
        } catch (t: Throwable) {
            KeyProbe.Unknown
        }
    }

    suspend fun detectAuthMode(baseUrl: String, apiKey: String): String? =
        (runCatching { probeApiKey(baseUrl, apiKey) }.getOrNull() as? KeyProbe.Accepted)?.mode

    /**
     * Returns the canonical playback URL for a Dispatcharr channel via the
     * proxy. iOS uses `/proxy/ts/stream/<uuid>` (line 2128). UUID is preferred
     * over numeric id because Dispatcharr can apply failover on the UUID path.
     */
    fun streamUrl(baseUrl: String, channelUuid: String): String =
        "${baseUrl.trimEnd('/')}/proxy/ts/stream/$channelUuid"

    /**
     * Catch-up playback credentials. Dispatcharr's /timeshift/ endpoint (dev,
     * PR #1242) authenticates with PATH-embedded XC output credentials only --
     * the Django username plus the user's `custom_properties.xc_password` --
     * with no ApiKey/Bearer alternative. The UserSerializer returns
     * custom_properties un-redacted on /me/, so a Direct-Connect source can
     * fetch both halves from the same endpoint that supplied its api_key,
     * without ever prompting. Returns null when the server has no xc_password
     * configured for this user (XC output not set up), which also means the
     * timeshift endpoint would reject playback anyway. Confirmed with the
     * Dispatcharr lead dev that a native API-authenticated route may come
     * later; this is the supported surface today.
     */
    suspend fun fetchXcCredentials(baseUrl: String, apiKey: String): Pair<String, String>? =
        runCatching {
            val url = "${baseUrl.trimEnd('/')}/api/accounts/users/me/"
            val response = client.get(url) { applyAuth(apiKey) }
            if (!response.status.isSuccess()) return@runCatching null
            val me: MeResponse = response.body()
            val xcPassword = (me.customProperties?.get("xc_password") as? JsonPrimitive)
                ?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?: return@runCatching null
            me.username to xcPassword
        }.getOrNull()

    /** POST /api/catchup/sessions/ response (task #149 native catch-up,
     *  Dispatcharr dev PR #1432). `playbackUrl` is server-relative
     *  ("/proxy/catchup/<uuid>?session_id=...") and header-free by
     *  design; open it within the 60s handshake window, after which the
     *  session lives on a 10-minute sliding idle TTL refreshed by each
     *  range/seek request. */
    @Serializable
    data class CatchupSessionResponse(
        @SerialName("session_id") val sessionId: String,
        @SerialName("playback_url") val playbackUrl: String,
        @SerialName("expires_at") val expiresAt: Long = 0,
    )

    /** Outcome of a native catch-up session mint. `Unsupported` means the
     *  endpoint 404ed (stable-tag server without PR #1432, or an unknown
     *  channel uuid - both fall back to the XC /timeshift/ path). */
    sealed class CatchupSessionResult {
        data class Created(val session: CatchupSessionResponse) : CatchupSessionResult()
        data object Unsupported : CatchupSessionResult()
        data class Error(val message: String) : CatchupSessionResult()
    }

    /**
     * Mint a native catch-up playback session (task #149). Normal
     * ApiKey/JWT auth on the mint; the returned playback URL carries the
     * session in its query string so the player itself sends no headers.
     * `startMillis` is the programme's UTC broadcast start (which
     * archived show to play - or programmeStart+offset for the
     * floored-minute seek model); rendered as ISO-8601 UTC, one of the
     * server's accepted shapes.
     *
     * Task #183: `durationMinutes` is OUR guide's programme length. The
     * server (dev 14bfd25d) prefers it over its EPG-derived duration and
     * adds its own provider-lag buffer, so send the exact length - do
     * not pre-pad. Older servers ignore unknown fields; safe always.
     */
    suspend fun createCatchupSession(
        baseUrl: String,
        apiKey: String,
        channelUuid: String,
        startMillis: Long,
        durationMinutes: Int? = null,
    ): CatchupSessionResult = runCatching {
        val url = "${baseUrl.trimEnd('/')}/api/catchup/sessions/"
        val startIso = java.time.Instant.ofEpochMilli(startMillis)
            .truncatedTo(java.time.temporal.ChronoUnit.SECONDS)
            .toString()
        val response = client.post(url) {
            applyAuth(apiKey)
            contentType(ContentType.Application.Json)
            setBody(
                buildJsonObject {
                    put("channel_uuid", JsonPrimitive(channelUuid))
                    put("start", JsonPrimitive(startIso))
                    durationMinutes?.takeIf { it >= 1 }
                        ?.let { put("duration", JsonPrimitive(it)) }
                },
            )
        }
        when {
            response.status.isSuccess() -> {
                val session: CatchupSessionResponse = response.body()
                android.util.Log.i("DispatcharrCatchup", "native session minted id=${session.sessionId.take(8)} start=$startIso")
                CatchupSessionResult.Created(session)
            }
            response.status.value == 404 ->
                // Endpoint absent (pre-PR-#1432 server) or channel unknown;
                // either way the caller falls back to the XC path.
                CatchupSessionResult.Unsupported
            else ->
                CatchupSessionResult.Error("HTTP ${response.status.value} on catch-up session mint")
        }
    }.getOrElse { CatchupSessionResult.Error(it.message ?: "catch-up session mint failed") }

    /**
     * Best-effort revoke of a native catch-up session when the player
     * closes (frees the server's per-session provider slot ahead of the
     * idle TTL). The route requires the TRAILING SLASH - Django
     * redirects/404s without it. Failures are swallowed; the sliding TTL
     * reaps abandoned sessions anyway.
     */
    suspend fun deleteCatchupSession(baseUrl: String, apiKey: String, sessionId: String) {
        runCatching {
            val url = "${baseUrl.trimEnd('/')}/api/catchup/sessions/$sessionId/"
            client.delete(url) { applyAuth(apiKey) }
        }
    }

    /**
     * Task #183: report the local playhead / pause state for a native
     * catch-up session (POST /api/catchup/sessions/<id>/position/, dev
     * 6f62d807). Keeps the server's admin stats aligned with what the
     * viewer sees after local pause/scrub AND refreshes the session's
     * idle TTL - which protects a long-paused session from expiring. It
     * does NOT seek the stream. Trailing slash required (Django).
     *
     * Returns false ONLY when the endpoint is absent (404, stable-tag
     * server): the caller should stop reporting for this playback.
     * Transient failures return true so reporting continues.
     */
    suspend fun reportCatchupPosition(
        baseUrl: String,
        apiKey: String,
        sessionId: String,
        positionSecs: Double,
        paused: Boolean,
    ): Boolean = runCatching {
        val url = "${baseUrl.trimEnd('/')}/api/catchup/sessions/$sessionId/position/"
        val response = client.post(url) {
            applyAuth(apiKey)
            contentType(ContentType.Application.Json)
            setBody(
                buildJsonObject {
                    put("position_secs", JsonPrimitive(positionSecs.coerceAtLeast(0.0)))
                    put("paused", JsonPrimitive(paused))
                },
            )
        }
        if (response.status.value == 404) {
            android.util.Log.i("DispatcharrCatchup", "position endpoint absent (404) - disabling reports")
            false
        } else {
            true
        }
    }.getOrDefault(true)

    // NOTE: an earlier revision pre-resolved the timeshift 301 here to pin the
    // ?session_id=. That is WRONG for Dispatcharr: the server binds a session's
    // serving generator to the request that created it, so a throwaway probe
    // that opens then closes spends the session and the player's real open then
    // 404s (verified on device). The player is given the raw timeshift URL and
    // follows the 301 itself, keeping one live session for the whole playback.

    /**
     * POST /api/channels/recordings/, schedules a server-side DVR recording.
     * Mirrors iOS DispatcharrAPI.createRecording (StreamingAPIs.swift:2334).
     *
     * The iOS implementation supports an `applyServerOffsets` mode where the
     * caller embeds a `program` dict and lets Dispatcharr re-apply its own
     * pre/post-roll defaults. Phase 9a always passes the pre-rolled times
     * directly so the math is obvious; Phase 9b can revisit when local
     * recordings need parity.
     */
    suspend fun createRecording(
        baseUrl: String,
        apiKey: String,
        channelId: Int,
        startIso: String,
        endIso: String,
        title: String,
        description: String,
        comskip: Boolean,
    ): DispatcharrRecording {
        val customProps = buildJsonObject {
            put("title", JsonPrimitive(title))
            put("description", JsonPrimitive(description))
            if (comskip) put("comskip", JsonPrimitive(true))
        }
        val body = buildJsonObject {
            put("channel", JsonPrimitive(channelId))
            put("start_time", JsonPrimitive(startIso))
            put("end_time", JsonPrimitive(endIso))
            put("custom_properties", customProps)
        }
        val url = "${baseUrl.trimEnd('/')}/api/channels/recordings/"
        val response: HttpResponse = client.post(url) {
            applyAuth(apiKey)
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        dvrWriteForbiddenCheck(response)
        unauthorizedCheck(response, url)
        if (!response.status.isSuccess()) {
            throw DispatcharrError.Transport(
                dvrPermissionMessage(response.status.value)
                    ?: "Recording create failed: HTTP ${response.status.value} ${response.status.description}",
            )
        }
        return response.body()
    }

    /**
     * POST /api/channels/series-rules/, a Dispatcharr series recording rule
     * (Every episode / New episodes only / custom match). Apple parity:
     * DispatcharrAPI.createSeriesRule. Fields per Dispatcharr's
     * SeriesRuleRequest: tvg_id (blank = every channel), mode all|new,
     * untagged_is_new, title + title_mode (exact|contains|search|regex),
     * description + description_mode (contains|search|regex), channel_id.
     */
    suspend fun createSeriesRule(
        baseUrl: String,
        apiKey: String,
        tvgId: String?,
        mode: String,
        untaggedIsNew: Boolean,
        title: String,
        titleMode: String,
        description: String,
        descriptionMode: String,
        channelId: Int?,
    ) {
        val body = buildJsonObject {
            put("tvg_id", JsonPrimitive(tvgId.orEmpty()))
            put("mode", JsonPrimitive(mode))
            if (mode == "new" && untaggedIsNew) put("untagged_is_new", JsonPrimitive(true))
            put("title", JsonPrimitive(title))
            put("title_mode", JsonPrimitive(titleMode))
            if (description.isNotBlank()) {
                put("description", JsonPrimitive(description))
                put("description_mode", JsonPrimitive(descriptionMode))
            }
            if (channelId != null) put("channel_id", JsonPrimitive(channelId))
        }
        val url = "${baseUrl.trimEnd('/')}/api/channels/series-rules/"
        val response: HttpResponse = client.post(url) {
            applyAuth(apiKey)
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        unauthorizedCheck(response, url)
        if (!response.status.isSuccess()) {
            throw DispatcharrError.Transport(
                "Series rule create failed: HTTP ${response.status.value} ${response.status.description}",
            )
        }
    }

    /**
     * POST /api/channels/series-rules/evaluate/, schedule the recordings a
     * rule matches right now (synchronous on the server). Returns the count
     * of recordings the server reports as created, or -1 when it does not say.
     */
    suspend fun evaluateSeriesRules(baseUrl: String, apiKey: String, tvgId: String?): Int {
        val body = buildJsonObject { if (!tvgId.isNullOrBlank()) put("tvg_id", JsonPrimitive(tvgId)) }
        val url = "${baseUrl.trimEnd('/')}/api/channels/series-rules/evaluate/"
        val response: HttpResponse = client.post(url) {
            applyAuth(apiKey)
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        unauthorizedCheck(response, url)
        if (!response.status.isSuccess()) {
            throw DispatcharrError.Transport(
                "Series rule evaluate failed: HTTP ${response.status.value} ${response.status.description}",
            )
        }
        val obj = runCatching { response.body<JsonObject>() }.getOrNull() ?: return -1
        for (key in listOf("created", "scheduled", "count", "recordings_created")) {
            val v = obj[key]
            val n = (v as? JsonPrimitive)?.content?.toIntOrNull()
            if (n != null) return n
        }
        return -1
    }

    /**
     * GET /api/channels/recordings/, returns every recording the active user
     * can see. Client filters by status (scheduled / recording / completed /
     * failed / stopped) for the DVR tab filter chips.
     */
    /** Off-main hop (Onn boxes 2026-09-02): the JSON decode of this response ran on the caller's
     *  dispatcher, i.e. the main thread when called from a ViewModel scope, and starved input on slow boxes. */
    suspend fun listRecordings(baseUrl: String, apiKey: String): List<DispatcharrRecording> =
        withContext(Dispatchers.IO) { listRecordingsImpl(baseUrl, apiKey) }

    private suspend fun listRecordingsImpl(baseUrl: String, apiKey: String): List<DispatcharrRecording> =
        fetchListOrResults("${baseUrl.trimEnd('/')}/api/channels/recordings/", apiKey)

    /**
     * PATCH /api/channels/recordings/{id}/, partial-update a scheduled DVR
     * row. Used by the DVR-tab edit sheet to bump pre-roll / post-roll on an
     * already-scheduled recording without canceling and re-creating it (which
     * would lose the row's id and any custom_properties Dispatcharr added).
     *
     * Currently we only mutate start_time, end_time, and the title/description
     * embedded in custom_properties. The Dispatcharr REST ViewSet accepts
     * either a full PUT or partial PATCH; PATCH is safer because we don't
     * have to round-trip every field the server filled in.
     */
    suspend fun updateRecording(
        baseUrl: String,
        apiKey: String,
        recordingId: Int,
        startIso: String,
        endIso: String,
        title: String,
        description: String,
    ): DispatcharrRecording {
        val customProps = buildJsonObject {
            put("title", JsonPrimitive(title))
            put("description", JsonPrimitive(description))
        }
        val body = buildJsonObject {
            put("start_time", JsonPrimitive(startIso))
            put("end_time", JsonPrimitive(endIso))
            put("custom_properties", customProps)
        }
        val url = "${baseUrl.trimEnd('/')}/api/channels/recordings/$recordingId/"
        val response: HttpResponse = client.patch(url) {
            applyAuth(apiKey)
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        unauthorizedCheck(response, url)
        if (!response.status.isSuccess()) {
            throw DispatcharrError.Transport(
                "Recording update failed: HTTP ${response.status.value} ${response.status.description}",
            )
        }
        return response.body()
    }

    /**
     * GET /api/vod/movies/?page_size=100, first page of VOD movies. iOS
     * walks all pages via fetchAllPages; the Android first cut shows page 1
     * and a "Load more" affordance lands when the user request comes.
     */
    suspend fun getVODMoviesFirstPage(baseUrl: String, apiKey: String): VODMoviesPage =
        getVODMoviesPage("${baseUrl.trimEnd('/')}/api/vod/movies/?page_size=100", apiKey)

    /**
     * Audit task #42: fetch an arbitrary VOD movies page by its absolute URL
     * (typically the `next` cursor returned by the previous page). Same
     * envelope shape, same auth headers. OnDemandViewModel loops on this
     * after the first-page paint to backfill the full library.
     */
    /** Off-main hop (Onn boxes 2026-09-02): the JSON decode of this response ran on the caller's
     *  dispatcher, i.e. the main thread when called from a ViewModel scope, and starved input on slow boxes. */
    suspend fun getVODMoviesPage(url: String, apiKey: String): VODMoviesPage =
        withContext(vodDecodeDispatcher) { getVODMoviesPageImpl(url, apiKey) }

    private suspend fun getVODMoviesPageImpl(url: String, apiKey: String): VODMoviesPage {
        val response: HttpResponse = client.get(url) { applyAuth(apiKey) }
        unauthorizedCheck(response, url)
        if (!response.status.isSuccess()) {
            throw DispatcharrError.Transport("VOD movies fetch failed: HTTP ${response.status.value}")
        }
        val raw: JsonElement = response.body()
        val trustedHost = runCatching { java.net.URI(url).host }.getOrNull()
        return when {
            raw is JsonArray -> VODMoviesPage(
                count = raw.size,
                next = null,
                results = raw.map { json.decodeFromJsonElement(serializer<DispatcharrVODMovie>(), it) },
            )
            raw is JsonObject -> {
                val results = (raw["results"] as? JsonArray)?.map {
                    json.decodeFromJsonElement(serializer<DispatcharrVODMovie>(), it)
                } ?: emptyList()
                val count = (raw["count"]?.toString()?.toIntOrNull()) ?: results.size
                val rawNext = raw["next"]?.toString()?.trim('"')?.takeIf { it.isNotBlank() && it != "null" }
                // Pin the next-page cursor to the same origin to prevent a
                // compromised server from redirecting to an attacker host and
                // harvesting the API key on the follow-up fetch.
                val next = rawNext?.takeIf { cursor ->
                    val cursorHost = runCatching { java.net.URI(cursor).host }.getOrNull()
                    cursorHost != null && trustedHost != null && cursorHost.equals(trustedHost, ignoreCase = true)
                }
                VODMoviesPage(count = count, next = next, results = results)
            }
            else -> throw IllegalStateException("Unexpected /api/vod/movies/ shape: ${raw::class.simpleName}")
        }
    }

    /**
     * GET /api/vod/series/?page_size=100, first page of VOD series. Mirrors
     * iOS DispatcharrAPI.getVODSeries (StreamingAPIs.swift:1727), pagination
     * support deferred until the user hits the bottom of the grid.
     */
    suspend fun getVODSeriesFirstPage(baseUrl: String, apiKey: String): VODSeriesPage =
        getVODSeriesPage("${baseUrl.trimEnd('/')}/api/vod/series/?page_size=100", apiKey)

    /** Audit task #42: fetch an arbitrary VOD series page by absolute URL. */
    /** Off-main hop (Onn boxes 2026-09-02): the JSON decode of this response ran on the caller's
     *  dispatcher, i.e. the main thread when called from a ViewModel scope, and starved input on slow boxes. */
    suspend fun getVODSeriesPage(url: String, apiKey: String): VODSeriesPage =
        withContext(vodDecodeDispatcher) { getVODSeriesPageImpl(url, apiKey) }

    /**
     * GET /api/vod/series/<id>/ -- one series by primary key. Used when a
     * Continue Watching / Watchlist row points at a series the capped or
     * filtered library walk never loaded, so the detail screen can still open.
     */
    suspend fun getVODSeriesById(baseUrl: String, apiKey: String, id: Int): DispatcharrVODSeries =
        withContext(vodDecodeDispatcher) {
            val url = "${baseUrl.trimEnd('/')}/api/vod/series/$id/"
            val response: HttpResponse = client.get(url) { applyAuth(apiKey) }
            unauthorizedCheck(response, url)
            if (!response.status.isSuccess()) {
                throw DispatcharrError.Transport("VOD series $id fetch failed: HTTP ${response.status.value}")
            }
            val raw: JsonElement = response.body()
            json.decodeFromJsonElement(serializer<DispatcharrVODSeries>(), raw)
        }

    private suspend fun getVODSeriesPageImpl(url: String, apiKey: String): VODSeriesPage {
        val response: HttpResponse = client.get(url) { applyAuth(apiKey) }
        unauthorizedCheck(response, url)
        if (!response.status.isSuccess()) {
            throw DispatcharrError.Transport("VOD series fetch failed: HTTP ${response.status.value}")
        }
        val raw: JsonElement = response.body()
        val trustedHost = runCatching { java.net.URI(url).host }.getOrNull()
        return when {
            raw is JsonArray -> VODSeriesPage(
                count = raw.size,
                next = null,
                results = raw.map { json.decodeFromJsonElement(serializer<DispatcharrVODSeries>(), it) },
            )
            raw is JsonObject -> {
                val results = (raw["results"] as? JsonArray)?.map {
                    json.decodeFromJsonElement(serializer<DispatcharrVODSeries>(), it)
                } ?: emptyList()
                val count = (raw["count"]?.toString()?.toIntOrNull()) ?: results.size
                val rawNext = raw["next"]?.toString()?.trim('"')?.takeIf { it.isNotBlank() && it != "null" }
                val next = rawNext?.takeIf { cursor ->
                    val cursorHost = runCatching { java.net.URI(cursor).host }.getOrNull()
                    cursorHost != null && trustedHost != null && cursorHost.equals(trustedHost, ignoreCase = true)
                }
                VODSeriesPage(count = count, next = next, results = results)
            }
            else -> throw IllegalStateException("Unexpected /api/vod/series/ shape: ${raw::class.simpleName}")
        }
    }

    /**
     * GET /api/vod/movies/?page_size=N&category=<name>|movie -- first page of
     * movies in ONE Dispatcharr VOD category. The movie LIST response omits the
     * item's category (custom_properties.category_id is absent on this server;
     * verified: unfiltered rows carry only actors/director/backdrop_path), so a
     * per-category fetch is the only way to know a movie's real group. Dispatcharr
     * MovieFilter.filter_category matches m3u_relations__category name+type when
     * the value is "name|type"; a bare name is ambiguous across the movie/series
     * category namespaces, so we pin |movie. Mirrors iOS StreamingAPIs.swift
     * moviesPath(category:) (line 2046). Caller walks .next via getVODMoviesPage.
     */
    /** Off-main hop (Onn boxes 2026-09-02): the JSON decode of this response ran on the caller's
     *  dispatcher, i.e. the main thread when called from a ViewModel scope, and starved input on slow boxes. */
    suspend fun getVODMoviesByCategory(
        baseUrl: String,
        apiKey: String,
        category: String,
        pageSize: Int = 100,
    ): VODMoviesPage =
        withContext(vodDecodeDispatcher) { getVODMoviesByCategoryImpl(baseUrl, apiKey, category, pageSize) }

    private suspend fun getVODMoviesByCategoryImpl(
        baseUrl: String,
        apiKey: String,
        category: String,
        pageSize: Int = 100,
    ): VODMoviesPage {
        // Always pin the type: Dispatcharr splits on the LAST pipe, so a
        // provider name like "|DE| NETFLIX" needs "|movie" appended too. The
        // old contains('|') test sent those untyped and every such category
        // failed (204 of them on Logan's account, 2026-09-08).
        return getVODMoviesPage(vodCategoryUrl(baseUrl, isMovie = true, category, pageSize), apiKey)
    }

    /**
     * Host-free query for one VOD category walk ("page_size=100&category=..."),
     * or the unfiltered walk when [category] is blank. The catalog sweep saves
     * this (and each page's `next` query) so a resumed walk rebuilds the URL
     * against the CURRENT base: a LAN/WAN switch between runs never replays a
     * stale host.
     */
    fun vodCategoryQuery(isMovie: Boolean, category: String, pageSize: Int = 100): String {
        if (category.isBlank()) return "page_size=$pageSize"
        val suffix = if (isMovie) "|movie" else "|series"
        // Always pin the type: Dispatcharr splits on the LAST pipe, so a
        // provider name like "|DE| NETFLIX" needs the suffix appended too.
        val typed = if (category.endsWith(suffix)) category else "$category$suffix"
        return "page_size=$pageSize&category=" + java.net.URLEncoder.encode(typed, "UTF-8")
    }

    /** Absolute list URL for [query] (see [vodCategoryQuery]) against [baseUrl]. */
    fun vodListUrl(baseUrl: String, isMovie: Boolean, query: String): String =
        "${baseUrl.trimEnd('/')}/api/vod/${if (isMovie) "movies" else "series"}/?$query"

    private fun vodCategoryUrl(baseUrl: String, isMovie: Boolean, category: String, pageSize: Int): String =
        vodListUrl(baseUrl, isMovie, vodCategoryQuery(isMovie, category, pageSize))

    /** Series counterpart of [getVODMoviesByCategory]; pins |series. Mirrors iOS
     *  StreamingAPIs.swift seriesPath(category:) (line 2061). */
    /** Off-main hop (Onn boxes 2026-09-02): the JSON decode of this response ran on the caller's
     *  dispatcher, i.e. the main thread when called from a ViewModel scope, and starved input on slow boxes. */
    suspend fun getVODSeriesByCategory(
        baseUrl: String,
        apiKey: String,
        category: String,
        pageSize: Int = 100,
    ): VODSeriesPage =
        withContext(vodDecodeDispatcher) { getVODSeriesByCategoryImpl(baseUrl, apiKey, category, pageSize) }

    private suspend fun getVODSeriesByCategoryImpl(
        baseUrl: String,
        apiKey: String,
        category: String,
        pageSize: Int = 100,
    ): VODSeriesPage {
        return getVODSeriesPage(vodCategoryUrl(baseUrl, isMovie = false, category, pageSize), apiKey)
    }

    /**
     * GET /api/vod/categories/ - every VOD category (movie + series) the
     * server knows, as a plain JSON array (no pagination). The list payloads
     * from /api/vod/movies|series/ carry an item's category ONLY inside
     * `custom_properties.category_id`, so this endpoint is the id -> name
     * join table for the On Demand group filter. A `category_type` query
     * param exists server-side but one unfiltered fetch covers both tabs.
     */
    /** Off-main hop (Onn boxes 2026-09-02): the JSON decode of this response ran on the caller's
     *  dispatcher, i.e. the main thread when called from a ViewModel scope, and starved input on slow boxes. */
    suspend fun getVODCategories(baseUrl: String, apiKey: String): List<DispatcharrVODCategory> =
        withContext(Dispatchers.IO) { getVODCategoriesImpl(baseUrl, apiKey) }

    private suspend fun getVODCategoriesImpl(baseUrl: String, apiKey: String): List<DispatcharrVODCategory> =
        fetchListOrResults("${baseUrl.trimEnd('/')}/api/vod/categories/", apiKey)

    /**
     * GET /api/vod/movies/<id>/provider-info/, rich-metadata fetch for a
     * single movie. Mirrors iOS DispatcharrAPI.getMovieProviderInfo
     * (StreamingAPIs.swift line 1702). Returns the cast / director / country /
     * trailer URL / backdrop paths that the slim list endpoint doesn't carry.
     *
     * Latency caveat: Dispatcharr server-side throttles refresh to 24h per
     * movie. The first call for a never-visited movie synchronously triggers
     * `refresh_movie_advanced_data` upstream and can take several seconds;
     * subsequent calls within 24h return immediately from cache. Render
     * whatever's available immediately and upgrade fields when this resolves.
     */
    suspend fun getMovieProviderInfo(baseUrl: String, apiKey: String, movieId: Int): DispatcharrVODProviderInfo {
        val url = "${baseUrl.trimEnd('/')}/api/vod/movies/$movieId/provider-info/"
        val response: HttpResponse = client.get(url) { applyAuth(apiKey) }
        unauthorizedCheck(response, url)
        if (!response.status.isSuccess()) {
            throw DispatcharrError.Transport("Movie provider-info failed: HTTP ${response.status.value}")
        }
        return response.body()
    }

    /**
     * GET /api/vod/series/<id>/provider-info/, same lazy-refresh contract as
     * [getMovieProviderInfo] but for series. Dispatcharr internally calls
     * this `series_info()`; same 24h server-side throttle, same first-call
     * latency note. Mirrors iOS DispatcharrAPI.getSeriesProviderInfo
     * (StreamingAPIs.swift line 1718).
     */
    @OptIn(ExperimentalSerializationApi::class)
    suspend fun getSeriesProviderInfo(baseUrl: String, apiKey: String, seriesId: Int): DispatcharrVODProviderInfo {
        val url = "${baseUrl.trimEnd('/')}/api/vod/series/$seriesId/provider-info/"
        // GH #87: the series blob carries the upstream get_series_info payload
        // under custom_properties, including an `episodes` dict for EVERY
        // season (20+ seasons of American Dad = several MB). Decode it from
        // the stream into the slim models so the parser SKIPS that subtree
        // instead of building a JsonObject of it on a 512 MB heap.
        return withContext(Dispatchers.IO) {
            client.prepareGet(url) { applyAuth(apiKey) }.execute { response ->
                unauthorizedCheck(response, url)
                if (!response.status.isSuccess()) {
                    throw DispatcharrError.Transport("Series provider-info failed: HTTP ${response.status.value}")
                }
                json.decodeFromStream<DispatcharrVODProviderInfo>(response.bodyAsChannel().toInputStream())
            }
        }
    }

    /**
     * GET /api/vod/movies/<id>/providers/ - every provider relation Dispatcharr
     * deduped into this one logical movie (one row per M3U account that carries
     * a copy). Backs the VOD "Version" picker: the user pins playback to a
     * specific provider copy by appending its stream_id / m3u_account_id to the
     * proxy URL (see [vodMovieUrl]). Plain JSON array; fetchListOrResults
     * tolerates a paginated shape from future builds.
     *
     * SECURITY: the payload nests the provider account's credentials under
     * m3u_account.profiles. [DispatcharrVODProviderRelation] decodes only the
     * fields the picker needs (ignoreUnknownKeys drops the rest) and callers
     * must never log the raw body.
     */
    suspend fun getMovieProviders(
        baseUrl: String,
        apiKey: String,
        movieId: Int,
    ): List<DispatcharrVODProviderRelation> =
        fetchListOrResults("${baseUrl.trimEnd('/')}/api/vod/movies/$movieId/providers/", apiKey)

    /**
     * GET /api/vod/movies/<id>/provider-info/?relation_id=<n> - the MEASURED
     * properties of ONE provider copy. Same endpoint as
     * [getMovieProviderInfo], but pinned to a relation, so each copy reports
     * its own ffprobe results instead of the priority winner's.
     *
     * Same lazy-refresh caveat as its sibling: the first call for a copy the
     * server has never inspected triggers an upstream fetch and can take
     * several seconds, then caches for 24h. Callers should treat it as
     * progressive enrichment and render the picker before it returns.
     */
    suspend fun getMovieProviderMedia(
        baseUrl: String,
        apiKey: String,
        movieId: Int,
        relationId: Int,
    ): DispatcharrVODProviderMedia {
        val url = "${baseUrl.trimEnd('/')}/api/vod/movies/$movieId/provider-info/" +
            "?relation_id=$relationId"
        val response: HttpResponse = client.get(url) { applyAuth(apiKey) }
        unauthorizedCheck(response, url)
        if (!response.status.isSuccess()) {
            throw DispatcharrError.Transport("Movie provider-media failed: HTTP ${response.status.value}")
        }
        return response.body()
    }

    /**
     * GET /api/vod/series/<id>/providers/ - series counterpart of
     * [getMovieProviders]. Same row shape except the relation carries
     * external_series_id instead of stream_id; the tolerant decode handles
     * both. Episode playback pins the version via m3u_account_id only.
     */
    suspend fun getSeriesProviders(
        baseUrl: String,
        apiKey: String,
        seriesId: Int,
    ): List<DispatcharrVODProviderRelation> =
        fetchListOrResults("${baseUrl.trimEnd('/')}/api/vod/series/$seriesId/providers/", apiKey)

    /**
     * GET /api/vod/series/<id>/episodes/?page=N&page_size=100. Mirrors iOS
     * DispatcharrAPI.fetchEpisodesPage (StreamingAPIs.swift:2086). Phase
     * 10c-2 fetches page 1 only; long-running shows (One Piece etc.) will
     * paginate properly in a later cut.
     */
    /**
     * Every episode of a series. GH #87: pages are decoded from the response
     * STREAM into the slim [DispatcharrVODEpisode] (never a JsonElement DOM),
     * and `next` is walked so long-running shows (20+ seasons) load past the
     * first 100 rows. Pages are capped so a runaway `next` cannot loop.
     */
    @OptIn(ExperimentalSerializationApi::class)
    suspend fun getSeriesEpisodesFirstPage(
        baseUrl: String,
        apiKey: String,
        seriesId: Int,
        /** Called after every page with everything received so far, so the
         *  screen fills progressively while later pages load. */
        onPage: (suspend (List<DispatcharrVODEpisode>) -> Unit)? = null,
    ): VODEpisodesPage = withContext(Dispatchers.IO) {
        val base = baseUrl.trimEnd('/')
        // NOT /api/vod/series/<id>/episodes/: that action ignores paging,
        // walks every episode with a provider query each and embeds the
        // whole series record (custom_properties included) in every row.
        // Law & Order (1990) never produced a byte inside 60s on the
        // Streamer (2026-09-02). The episode list endpoint filters by
        // series, paginates, and orders by season/episode.
        var url: String? = "$base/api/vod/episodes/?series=$seriesId&page_size=100" +
            "&ordering=season_number,episode_number"
        val all = ArrayList<DispatcharrVODEpisode>()
        var count = 0
        var pages = 0
        while (url != null && pages < 100) {
            pages++
            val pageUrl = url
            val page: VODEpisodesPage = client.prepareGet(pageUrl) {
                applyAuth(apiKey)
                timeout { requestTimeoutMillis = 150_000; socketTimeoutMillis = 150_000 }
            }.execute { response ->
                unauthorizedCheck(response, pageUrl)
                if (!response.status.isSuccess()) {
                    throw DispatcharrError.Transport("Series episodes fetch failed: HTTP ${response.status.value}")
                }
                val raw = response.bodyAsChannel().toInputStream()
                // Peek past leading whitespace: a bare array (older builds)
                // streams as a sequence; the paginated object streams as a DTO.
                val pushback = java.io.PushbackInputStream(raw, 1)
                var first: Int
                do { first = pushback.read() } while (first == ' '.code || first == '\n'.code || first == '\r'.code || first == '\t'.code)
                if (first < 0) return@execute VODEpisodesPage(0, null, emptyList())
                pushback.unread(first)
                if (first == '['.code) {
                    val rows = json.decodeToSequence<DispatcharrVODEpisode>(pushback, DecodeSequenceMode.ARRAY_WRAPPED).toList()
                    VODEpisodesPage(count = rows.size, next = null, results = rows)
                } else {
                    val dto = json.decodeFromStream<VODEpisodesPageDto>(pushback)
                    VODEpisodesPage(count = dto.count ?: dto.results.size, next = dto.next?.takeIf { it.isNotBlank() }, results = dto.results)
                }
            }
            all += page.results
            count = maxOf(count, page.count)
            onPage?.invoke(all.toList())
            android.util.Log.i("DispatcharrClient", "series $seriesId episodes page $pages: +${page.results.size} (count=${page.count}, next=${page.next != null})")
            // `next` is absolute from the server; keep our base so a LAN/WAN
            // or scheme mismatch in the server's own hostname cannot break it.
            url = page.next?.let { n ->
                val idx = n.indexOf("/api/")
                if (idx >= 0) base + n.substring(idx) else n
            }
        }
        // Dispatcharr Sync keys episodes by the integer id: remember each uuid/id pair.
        runCatching { com.aeriotv.android.core.sync.dsync.VodIdSink.onEpisodes?.invoke(all.map { it.uuid to it.id }) }
        VODEpisodesPage(count = maxOf(count, all.size), next = null, results = all)
    }

    /**
     * Resolves the redirect-bound proxy URL to the session-bound playback URL
     * for an episode. Same mechanism as [resolveVODStreamUrl], Dispatcharr
     * emits a 301 to a one-time `/proxy/vod/episode/<uuid>/vod_<session>`
     * path that libmpv on Android can't follow itself.
     */
    suspend fun resolveVODEpisodeStreamUrl(
        baseUrl: String,
        apiKey: String,
        episodeUuid: String,
        streamId: Int? = null,
        /** VOD version pinning: routes the episode to a specific provider
         *  account's copy (server default priority + failover when null). */
        m3uAccountId: Int? = null,
    ): String = withContext(Dispatchers.IO) {
        val base = "${baseUrl.trimEnd('/')}/proxy/vod/episode/$episodeUuid"
        val params = buildList {
            if (streamId != null) add("stream_id=$streamId")
            if (m3uAccountId != null) add("m3u_account_id=$m3uAccountId")
        }
        val entry = if (params.isEmpty()) base else "$base?${params.joinToString("&")}"
        // X-API-Key only: this request creates the VOD session, and
        // Dispatcharr's VOD proxy sends that session's Authorization header to
        // the provider on every upstream fetch (VodSignIn).
        val request = Request.Builder()
            .url(entry)
            .header("X-API-Key", apiKey)
            .header("Accept", "*/*")
            .build()
        noRedirectOkHttp.newCall(request).execute().use { response ->
            val code = response.code
            if (code in 300..399) {
                val location = response.header("Location") ?: return@use entry
                if (location.startsWith("http://") || location.startsWith("https://")) {
                    location
                } else {
                    val originRoot = Regex("(https?://[^/]+)").find(baseUrl)?.value
                        ?: baseUrl.trimEnd('/')
                    originRoot + location
                }
            } else {
                entry
            }
        }
    }

    /**
     * Returns the unresolved Dispatcharr VOD entry URL for a movie. Mirrors
     * iOS DispatcharrAPI.proxyMovieURL (StreamingAPIs.swift:2105).
     *
     * The server emits a 301 from this URL to a session-bound path
     * (`/proxy/vod/movie/<uuid>/vod_<session>`). Callers that intend to hand
     * the URL to libmpv must first resolve the redirect via
     * [resolveVODStreamUrl] - libmpv on Android does not re-attach custom
     * HTTP headers on a 301 hop, so playback fails before the session URL
     * is reached.
     */
    fun vodMovieUrl(
        baseUrl: String,
        movieUuid: String,
        streamId: Int? = null,
        /** VOD version pinning: routes playback to a specific provider
         *  account's copy. stream_id wins server-side when both are set;
         *  neither param keeps the server's priority + failover default. */
        m3uAccountId: Int? = null,
    ): String {
        val base = "${baseUrl.trimEnd('/')}/proxy/vod/movie/$movieUuid"
        val params = buildList {
            if (streamId != null) add("stream_id=$streamId")
            if (m3uAccountId != null) add("m3u_account_id=$m3uAccountId")
        }
        return if (params.isEmpty()) base else "$base?${params.joinToString("&")}"
    }

    /**
     * Hits Dispatcharr's VOD entry URL with redirects disabled and returns the
     * resolved session URL from the `Location` header. The session URL doesn't
     * require any further auth headers - it's a one-time playback handle the
     * server emits per request. Passing it to mpv works on the first try.
     *
     * Falls back to the entry URL if the response is unexpectedly non-3xx
     * (e.g. older Dispatcharr builds that serve direct content from the entry
     * path); mpv can still try that URL itself.
     */
    suspend fun resolveVODStreamUrl(
        baseUrl: String,
        apiKey: String,
        movieUuid: String,
        streamId: Int? = null,
        m3uAccountId: Int? = null,
    ): String = withContext(Dispatchers.IO) {
        val entry = vodMovieUrl(baseUrl, movieUuid, streamId, m3uAccountId)
        // X-API-Key only: this request creates the VOD session, and
        // Dispatcharr's VOD proxy sends that session's Authorization header to
        // the provider on every upstream fetch (VodSignIn).
        val request = Request.Builder()
            .url(entry)
            .header("X-API-Key", apiKey)
            .header("Accept", "*/*")
            .build()
        noRedirectOkHttp.newCall(request).execute().use { response ->
            val code = response.code
            if (code in 300..399) {
                val location = response.header("Location") ?: return@use entry
                if (location.startsWith("http://") || location.startsWith("https://")) {
                    location
                } else {
                    val originRoot = Regex("(https?://[^/]+)").find(baseUrl)?.value
                        ?: baseUrl.trimEnd('/')
                    originRoot + location
                }
            } else {
                entry
            }
        }
    }

    /**
     * POST /api/channels/recordings/{id}/comskip/, kick off commercial
     * detection / removal on a completed recording. Idempotent server-side
     * so repeated taps from the row context menu are safe (matches iOS
     * StreamingAPIs.swift line 2432 `applyComskip`).
     */
    suspend fun applyComskip(baseUrl: String, apiKey: String, recordingId: Int) {
        val url = "${baseUrl.trimEnd('/')}/api/channels/recordings/$recordingId/comskip/"
        val response: HttpResponse = client.post(url) { applyAuth(apiKey) }
        unauthorizedCheck(response, url)
        if (!response.status.isSuccess()) {
            throw DispatcharrError.Transport(
                "Remove Commercials failed: HTTP ${response.status.value} ${response.status.description}",
            )
        }
    }

    /**
     * POST /api/channels/recordings/{id}/stop/, stops an in-flight recording
     * early, keeping the partial file on disk. Caller should call
     * [deleteRecording] separately if they want the partial gone too
     * (matches iOS StreamingAPIs.swift line 2408 `stopRecording`).
     */
    suspend fun stopRecording(baseUrl: String, apiKey: String, recordingId: Int) {
        val url = "${baseUrl.trimEnd('/')}/api/channels/recordings/$recordingId/stop/"
        val response: HttpResponse = client.post(url) { applyAuth(apiKey) }
        unauthorizedCheck(response, url)
        if (!response.status.isSuccess()) {
            throw DispatcharrError.Transport(
                "Stop Recording failed: HTTP ${response.status.value} ${response.status.description}",
            )
        }
    }

    /**
     * GET /api/channels/channels/{channelId}/streams/, the ordered list of a
     * Dispatcharr channel's member streams (highest-priority first), each with
     * the quality stats Dispatcharr probed for it. [channelId] is the channel's
     * INTEGER pk (M3UChannel.dispatcharrChannelId). Direct Connect only.
     */
    suspend fun listChannelStreams(
        baseUrl: String,
        apiKey: String,
        channelId: Int,
    ): List<DispatcharrChannelStream> =
        fetchListOrResults(
            "${baseUrl.trimEnd('/')}/api/channels/channels/$channelId/streams/",
            apiKey,
        )

    /**
     * PATCH /api/channels/channels/<id>/ with `{"streams": [ids in order]}`:
     * persist a new failover order for the channel's member streams. Source:
     * Dispatcharr apps/channels/serializers.py ChannelSerializer.update, which
     * rewrites ChannelStream.order from the list position and DELETES any
     * member missing from the list, so callers must send the full membership
     * (as listed by [listChannelStreams]). Admin only server-side.
     * Returns the HTTP status; throws [StreamOrderSaveException] on non-2xx.
     */
    suspend fun updateChannelStreamOrder(
        baseUrl: String,
        apiKey: String,
        channelId: Int,
        streamIds: List<Int>,
    ): Int {
        val url = "${baseUrl.trimEnd('/')}/api/channels/channels/$channelId/"
        val response: HttpResponse = client.patch(url) {
            applyAuth(apiKey)
            contentType(ContentType.Application.Json)
            setBody(JsonObject(mapOf("streams" to JsonArray(streamIds.map { JsonPrimitive(it) }))))
        }
        // 403 here is the account's LEVEL (channel PATCH is IsAdmin), not a
        // rotated key: report it with the server's text instead of letting
        // unauthorizedCheck send it down the key-rebootstrap path.
        if (response.status.value == 403) {
            throw StreamOrderSaveException(403, dispatcharrErrorReason(runCatching { response.bodyAsText() }.getOrNull()))
        }
        unauthorizedCheck(response, url)
        if (!response.status.isSuccess()) {
            throw StreamOrderSaveException(
                response.status.value,
                dispatcharrErrorReason(runCatching { response.bodyAsText() }.getOrNull()),
            )
        }
        return response.status.value
    }

    /**
     * PATCH /api/channels/channels/<id>/ with `{"is_radio": flag}` (Mark as
     * Radio Channel / Unmark Radio Channel, admin only server-side). Returns
     * the HTTP status on 2xx; throws [StreamOrderSaveException] otherwise
     * (same status + server reason shape the Switch Stream save uses).
     */
    suspend fun updateChannelIsRadio(
        baseUrl: String,
        apiKey: String,
        channelId: Int,
        isRadio: Boolean,
    ): Int {
        val url = "${baseUrl.trimEnd('/')}/api/channels/channels/$channelId/"
        val response: HttpResponse = client.patch(url) {
            applyAuth(apiKey)
            contentType(ContentType.Application.Json)
            setBody(JsonObject(mapOf("is_radio" to JsonPrimitive(isRadio))))
        }
        if (response.status.value == 403) {
            throw StreamOrderSaveException(403, dispatcharrErrorReason(runCatching { response.bodyAsText() }.getOrNull()))
        }
        unauthorizedCheck(response, url)
        if (!response.status.isSuccess()) {
            throw StreamOrderSaveException(
                response.status.value,
                dispatcharrErrorReason(runCatching { response.bodyAsText() }.getOrNull()),
            )
        }
        return response.status.value
    }

    /**
     * GET /api/m3u/accounts/ -- the playlist's M3U source accounts. Used to map
     * a stream's m3u_account id to a human source name in the Switch Stream
     * picker ("which M3U is this stream from"). Direct Connect only.
     */
    suspend fun listM3uAccounts(
        baseUrl: String,
        apiKey: String,
    ): List<DispatcharrM3uAccount> =
        fetchListOrResults(
            "${baseUrl.trimEnd('/')}/api/m3u/accounts/",
            apiKey,
        )

    /**
     * POST /proxy/ts/change_stream/{channelUuid}, switch the channel's active
     * upstream to [streamId] (a Stream pk from [listChannelStreams]). Dispatcharr
     * swaps the source server-side behind the same /proxy/ts/stream/<uuid> URL;
     * the caller re-primes that URL so ExoPlayer pulls the new source. Keyed by
     * the channel UUID (the proxy path uses UUIDs, like [streamUrl]). Requires an
     * admin-level api_key (Direct Connect authenticates as admin).
     */
    /**
     * POST /proxy/ts/change_stream/{uuid}. Returns the resolved upstream URL the
     * server will swap to (from the response body's `url`), or null if absent.
     *
     * The caller gates its client-side re-prime on /proxy/ts/status reporting this
     * SAME url, NOT on stream_id: when the request lands on a non-owner worker
     * (owner:false) the switch is applied via a Redis event, and that event-apply
     * path on the server updates metadata.url but never metadata.stream_id (see
     * apps/proxy/live_proxy/server.py STREAM_SWITCH handler) -- so status.stream_id
     * stays stale even though the stream really did switch.
     */
    suspend fun changeStream(
        baseUrl: String,
        apiKey: String,
        channelUuid: String,
        streamId: Int,
    ): String? {
        val url = "${baseUrl.trimEnd('/')}/proxy/ts/change_stream/$channelUuid"
        val response: HttpResponse = client.post(url) {
            applyAuth(apiKey)
            contentType(ContentType.Application.Json)
            setBody(JsonObject(mapOf("stream_id" to JsonPrimitive(streamId))))
        }
        val respBody = runCatching { response.bodyAsText() }.getOrNull()
        android.util.Log.i(
            "DispatcharrSwitch",
            "change_stream POST $url stream_id=$streamId -> HTTP ${response.status.value} body=$respBody",
        )
        // 403 = the account is not an admin (change_stream is IsAdmin), not a
        // rotated key; keep it out of unauthorizedCheck's re-bootstrap path.
        if (response.status.value == 403) {
            throw DispatcharrHttpFailure(403, dispatcharrErrorReason(respBody))
        }
        unauthorizedCheck(response, url)
        if (!response.status.isSuccess()) {
            throw DispatcharrHttpFailure(response.status.value, dispatcharrErrorReason(respBody))
        }
        return respBody?.let { body ->
            runCatching {
                (kotlinx.serialization.json.Json.parseToJsonElement(body) as? JsonObject)
                    ?.get("url")?.let { (it as? JsonPrimitive)?.contentOrNull }
            }.getOrNull()
        }
    }

    /**
     * GET /proxy/ts/status/{channelUuid}, the channel's live status. Returns the
     * currently-active stream's pk (info['stream_id']). NOTE: this is only reliable
     * on first read / after an owner-direct switch; after an event-apply switch
     * (owner:false) the server leaves metadata.stream_id stale, so the caller
     * prefers the in-session selection. Used to radio-mark the active row in the
     * Switch Stream sheet when nothing has been switched yet this session.
     * Returns null when the channel has no active session or the call fails.
     */
    suspend fun getCurrentStreamId(
        baseUrl: String,
        apiKey: String,
        channelUuid: String,
    ): Int? {
        val url = "${baseUrl.trimEnd('/')}/proxy/ts/status/$channelUuid"
        val response: HttpResponse = client.get(url) { applyAuth(apiKey) }
        unauthorizedCheck(response, url)
        if (!response.status.isSuccess()) {
            android.util.Log.i("DispatcharrSwitch", "status $channelUuid -> HTTP ${response.status.value}")
            return null
        }
        val obj = runCatching { response.body<JsonElement>() }.getOrNull() as? JsonObject ?: return null
        val sid = (obj["stream_id"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
        android.util.Log.i("DispatcharrSwitch", "status $channelUuid -> stream_id=$sid")
        return sid
    }

    /**
     * Active upstream URL for a channel, read from /proxy/ts/status. Reliable
     * across both the owner-direct and event-apply switch paths (the server keeps
     * metadata.url current on both), unlike stream_id. Used to confirm a switch
     * landed before the client re-primes its connection.
     */
    suspend fun getCurrentStreamUrl(
        baseUrl: String,
        apiKey: String,
        channelUuid: String,
    ): String? {
        val url = "${baseUrl.trimEnd('/')}/proxy/ts/status/$channelUuid"
        val response: HttpResponse = client.get(url) { applyAuth(apiKey) }
        unauthorizedCheck(response, url)
        if (!response.status.isSuccess()) {
            android.util.Log.i("DispatcharrSwitch", "status $channelUuid -> HTTP ${response.status.value}")
            return null
        }
        val obj = runCatching { response.body<JsonElement>() }.getOrNull() as? JsonObject ?: return null
        val u = (obj["url"] as? JsonPrimitive)?.contentOrNull
        val sid = (obj["stream_id"] as? JsonPrimitive)?.contentOrNull
        android.util.Log.i("DispatcharrSwitch", "status $channelUuid -> url=${com.aeriotv.android.core.debug.LogSanitizer.maskStreamUrl(u)} stream_id=$sid")
        return u
    }

    /**
     * Live-session check behind the player's "Stream ended" card (see
     * StreamEndVerifier). A live stream that ends cleanly is only ever given
     * up on when THIS is provable:
     *
     *  1. GET /api/accounts/users/me/ -> `id` + `stream_limit`. A limit of 0
     *     (Dispatcharr's default) means unlimited, so nothing can be proven.
     *  2. GET /proxy/ts/status -> {"channels": [{channel_id, clients: [
     *     {client_id, user_id, connected_at}, ...]}, ...]} (apps/proxy/
     *     live_proxy/channel_status.py get_basic_channel_info). IsAdmin
     *     server-side, so a standard account gets 401/403 = unverifiable.
     *  3. Count this account's live sessions the same way the server counts
     *     them: unique channels when `ignore_same_channel_connections` is on,
     *     every client otherwise. The setting lives in the core settings group
     *     `user_limit_settings`; when it cannot be read we count UNIQUE
     *     CHANNELS, the count that makes stopping LESS likely.
     *  4. Stop only when that count is at or above the limit AND one of this
     *     account's other clients connected AFTER our own session started
     *     (the session that took our slot).
     *
     * Any failure answers "not verified": the caller keeps reconnecting.
     */
    suspend fun verifyStreamEndedByLimit(
        baseUrl: String,
        apiKey: String,
        ourChannelUuid: String?,
        ourConnectedAtEpochSec: Double,
    ): com.aeriotv.android.core.playback.StreamEndVerifier.Verdict {
        fun no(detail: String) =
            com.aeriotv.android.core.playback.StreamEndVerifier.Verdict(false, detail)
        val root = baseUrl.trimEnd('/')
        val me = client.get("$root/api/accounts/users/me/") { applyAuth(apiKey) }
        if (!me.status.isSuccess()) return no("users/me HTTP ${me.status.value}")
        val meObj = runCatching { me.body<JsonElement>() }.getOrNull() as? JsonObject
            ?: return no("users/me not readable")
        val userId = (meObj["id"] as? JsonPrimitive)?.contentOrNull
            ?: return no("users/me has no id")
        val streamLimit = (meObj["stream_limit"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0
        if (streamLimit <= 0) return no("account has no stream limit")

        val status = client.get("$root/proxy/ts/status") { applyAuth(apiKey) }
        if (!status.status.isSuccess()) return no("proxy status HTTP ${status.status.value}")
        val statusObj = runCatching { status.body<JsonElement>() }.getOrNull() as? JsonObject
            ?: return no("proxy status not readable")
        val channels = (statusObj["channels"] as? JsonArray) ?: return no("proxy status has no channels")

        // Best-effort: the same setting the server's check_user_stream_limits
        // reads. Unreadable (non-admin core settings) keeps the lenient count.
        val ignoreSameChannel = runCatching {
            val settings = client.get("$root/api/core/settings/") { applyAuth(apiKey) }
            if (!settings.status.isSuccess()) return@runCatching null
            val rows = runCatching { settings.body<JsonElement>() }.getOrNull() as? JsonArray
                ?: return@runCatching null
            val row = rows.mapNotNull { it as? JsonObject }
                .firstOrNull { (it["key"] as? JsonPrimitive)?.contentOrNull == "user_limit_settings" }
                ?: return@runCatching null
            val raw = (row["value"] as? JsonPrimitive)?.contentOrNull ?: return@runCatching null
            val group = runCatching { Json.parseToJsonElement(raw) }.getOrNull() as? JsonObject
                ?: return@runCatching null
            (group["ignore_same_channel_connections"] as? JsonPrimitive)?.booleanOrNull
        }.getOrNull()

        var ourSessions = 0
        val ourChannels = HashSet<String>()
        var newerElsewhere = false
        for (element in channels) {
            val channel = element as? JsonObject ?: continue
            val channelId = (channel["channel_id"] as? JsonPrimitive)?.contentOrNull
            val clients = (channel["clients"] as? JsonArray) ?: continue
            for (c in clients) {
                val cl = c as? JsonObject ?: continue
                if ((cl["user_id"] as? JsonPrimitive)?.contentOrNull != userId) continue
                ourSessions += 1
                channelId?.let { ourChannels.add(it) }
                val connectedAt = (cl["connected_at"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
                // "Newer than ours, somewhere else": either another channel, or
                // another client on this one. Our own (dead) session is never
                // newer than itself, so the comparison is safe either way.
                if (connectedAt != null && connectedAt > ourConnectedAtEpochSec &&
                    (channelId == null || channelId != ourChannelUuid)
                ) {
                    newerElsewhere = true
                }
            }
        }
        val counted = if (ignoreSameChannel == true) ourChannels.size else
            if (ignoreSameChannel == null) ourChannels.size else ourSessions
        val detail = "sessions=$ourSessions channels=${ourChannels.size} counted=$counted " +
            "limit=$streamLimit newerElsewhere=$newerElsewhere " +
            "ignoreSameChannel=${ignoreSameChannel ?: "unknown"}"
        return com.aeriotv.android.core.playback.StreamEndVerifier.Verdict(
            stopped = counted >= streamLimit && newerElsewhere,
            detail = detail,
        )
    }

    /**
     * Constructed playback URL for a Dispatcharr recording's raw media file.
     * The endpoint is `AllowAny` on the server (no auth headers required),
     * supports HTTP Range, and serves the raw media file. For a COMPLETED
     * recording this is the finalized file; for an IN-PROGRESS recording it
     * serves the partial captured so far (plain VOD, not a seekable DVR
     * window). Used as the fallback when the server doesn't report
     * custom_properties.file_url/output_file_url. Mirrors iOS
     * recordingPlaybackURL (StreamingAPIs.swift line 2444).
     */
    fun recordingPlaybackUrl(baseUrl: String, recordingId: Int): String =
        "${baseUrl.trimEnd('/')}/api/channels/recordings/$recordingId/file/"

    /** DELETE /api/channels/recordings/{id}/, cancels a scheduled recording or removes a completed file. */
    suspend fun deleteRecording(baseUrl: String, apiKey: String, recordingId: Int) {
        val url = "${baseUrl.trimEnd('/')}/api/channels/recordings/$recordingId/"
        val response: HttpResponse = client.delete(url) { applyAuth(apiKey) }
        dvrWriteForbiddenCheck(response)
        unauthorizedCheck(response, url)
        if (!response.status.isSuccess()) {
            throw DispatcharrError.Transport(
                dvrPermissionMessage(response.status.value)
                    ?: "Recording delete failed: HTTP ${response.status.value} ${response.status.description}",
            )
        }
    }

    /**
     * Logo URL for a channel that has a logoID. Dispatcharr serves through
     * `/api/channels/logos/<id>/cache/`. AllowAny on the server, no auth header
     * required (matches Coil's anonymous fetch).
     */
    fun logoUrl(baseUrl: String, logoId: Int): String =
        "${baseUrl.trimEnd('/')}/api/channels/logos/$logoId/cache/"

    /**
     * Cheap "did the VOD library change?" probe:
     * GET /api/vod/movies/?page_size=1&ordering=-created_at (and the series
     * counterpart). One row, so it costs a single tiny response, and it
     * answers both questions the background sweep gate asks: how many items
     * the server holds now, and when the newest one was added. Either value
     * differing from what the saved snapshot recorded means a sweep is worth
     * running before the user's cadence is up (Logan 2026-09-12).
     *
     * Nothing throws on a missing field: a server that omits created_at still
     * yields a usable count, and an empty newest stamp simply makes the count
     * the only signal.
     */
    suspend fun getVODMoviesChangeProbe(baseUrl: String, apiKey: String): VODChangeProbe =
        getVODChangeProbe("${baseUrl.trimEnd('/')}/api/vod/movies/?page_size=1&ordering=-created_at", apiKey)

    /** Series counterpart of [getVODMoviesChangeProbe]. */
    suspend fun getVODSeriesChangeProbe(baseUrl: String, apiKey: String): VODChangeProbe =
        getVODChangeProbe("${baseUrl.trimEnd('/')}/api/vod/series/?page_size=1&ordering=-created_at", apiKey)

    private suspend fun getVODChangeProbe(url: String, apiKey: String): VODChangeProbe =
        withContext(vodDecodeDispatcher) {
            val response: HttpResponse = client.get(url) { applyAuth(apiKey) }
            unauthorizedCheck(response, url)
            if (!response.status.isSuccess()) {
                throw DispatcharrError.Transport("VOD change probe failed: HTTP ${response.status.value}")
            }
            val raw: JsonElement = response.body()
            val results = when (raw) {
                is JsonArray -> raw
                is JsonObject -> raw["results"] as? JsonArray ?: JsonArray(emptyList())
                else -> JsonArray(emptyList())
            }
            val count = (raw as? JsonObject)?.get("count")?.toString()?.trim('"')?.toIntOrNull()
                ?: results.size
            val newest = (results.firstOrNull() as? JsonObject)?.let { row ->
                // created_at is what the ordering above sorts on; updated_at
                // and the primary key are accepted as fallbacks so a server
                // build that hides created_at still gives a usable signal.
                listOf("created_at", "updated_at", "id")
                    .firstNotNullOfOrNull { field ->
                        (row[field] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                    }
            }.orEmpty()
            VODChangeProbe(count = count, newest = newest)
        }
}

/**
 * Result of [DispatcharrClient.getVODMoviesChangeProbe]: the server's current
 * item count plus an opaque "newest item" stamp. Compared field-for-field
 * against the values the VOD snapshot recorded; any difference means the
 * library moved.
 */
data class VODChangeProbe(
    val count: Int,
    val newest: String,
)

@Serializable
data class VersionResponse(
    val version: String,
    val timestamp: String? = null,
)

@Serializable
data class LoginRequest(
    val username: String,
    val password: String,
)

@Serializable
data class JwtPair(
    val access: String,
    val refresh: String,
)

@Serializable
data class RefreshRequest(
    val refresh: String,
)

@Serializable
data class RefreshResponse(
    val access: String,
)

@Serializable
data class MeResponse(
    val id: Int,
    val username: String,
    /** Nullable + defaulted: a superuser created outside Dispatcharr's
     *  api_key-minting path carries none, and a strict decode turned that
     *  into a misleading "unexpected profile shape" error. The caller
     *  (fetchCurrentUserApiKey) turns null/blank into an actionable
     *  generate-an-API-key message instead. */
    @SerialName("api_key")
    val apiKey: String? = null,
    /** Dispatcharr account level: 10 = admin, 1 = standard, 0 = streamer. Only
     *  admins (>= 10) can POST server recordings. Nullable + defaulted so older
     *  servers without the field still parse. */
    @SerialName("user_level")
    val userLevel: Int? = null,
    /** Child-safety: the Channel Profile id(s) ASSIGNED to this account on the
     *  server (e.g. a "Kids" profile = [44]). /api/channels/channels/ ignores
     *  this and returns EVERY channel, so the load path intersects against the
     *  union of these profiles' memberships. Empty (admin, or older servers /
     *  payloads that omit the key) = no account filter. Mirrors iOS 3eb4ae3d8
     *  DispatcharrUser.channelProfiles (decodeIfPresent ?? []). */
    @SerialName("channel_profiles")
    val channelProfiles: List<Int> = emptyList(),
    /** Django superuser flag. A superuser is a Dispatcharr admin regardless of
     *  its custom user_level (often still 0 for accounts created before the
     *  v0.20.0 createsuperuser fix, or via the API). Defaulted false so older
     *  payloads that omit the key still parse. */
    @SerialName("is_superuser")
    val isSuperuser: Boolean = false,
    /** Django staff flag; also treated as admin-equivalent, matching
     *  Dispatcharr's historical is_superuser/is_staff admin checks. */
    @SerialName("is_staff")
    val isStaff: Boolean = false,
    /** The user's custom-properties JSON. Carries `xc_password` -- the XC
     *  output credential the /timeshift/ catch-up endpoint authenticates with
     *  (path creds only; no ApiKey support there in Dispatcharr dev). The
     *  UserSerializer returns it un-redacted on /me/, so a Direct-Connect
     *  source can build catch-up URLs without prompting. Kept as a raw
     *  JsonObject: the dict is admin-shaped and free-form. */
    @SerialName("custom_properties")
    val customProperties: JsonObject? = null,
    /** Concurrent stream cap (0 = unlimited). Informational on the profile row. */
    @SerialName("stream_limit")
    val streamLimit: Int = 0,
)

/** One row of GET /api/accounts/users/ (admin only), for Add Profile. Field
 *  names per Dispatcharr apps/accounts/serializers.py UserSerializer. */
@Serializable
data class DispatcharrUserSummary(
    val id: Int,
    val username: String,
    /** Returned to admins by Dispatcharr (measured on Logan's server
     *  2026-10-17); null or blank when the user never minted a key. */
    @SerialName("api_key") val apiKey: String? = null,
    @SerialName("user_level") val userLevel: Int? = null,
    @SerialName("stream_limit") val streamLimit: Int = 0,
    @SerialName("is_superuser") val isSuperuser: Boolean = false,
    @SerialName("is_staff") val isStaff: Boolean = false,
    @SerialName("custom_properties") val customProperties: JsonObject? = null,
    /** Assigned Channel Profile ids; empty = All channels. */
    @SerialName("channel_profiles") val channelProfiles: List<Int> = emptyList(),
)

@Serializable
data class DispatcharrGroup(
    val id: Int,
    val name: String,
)

/**
 * One row from `/api/channels/profiles/`. `channels` is the list of member
 * channel ids (matching [DispatcharrChannel.id]) used to filter a playlist
 * down to a single profile. Tolerant of older builds that omit `channels`.
 */
@Serializable
data class DispatcharrProfile(
    val id: Int,
    val name: String,
    val channels: List<Int> = emptyList(),
)

@Serializable
data class DispatcharrChannel(
    val id: Int,
    val name: String,
    val uuid: String? = null,
    @SerialName("channel_number")
    val channelNumber: Double? = null,
    @SerialName("logo_id")
    val logoId: Int? = null,
    @SerialName("channel_group_id")
    val channelGroupId: Int? = null,
    @SerialName("tvg_id")
    val tvgId: String? = null,
    @SerialName("epg_data_id")
    val epgDataId: Int? = null,
    @SerialName("effective_epg_data_id")
    val effectiveEpgDataId: Int? = null,
    /** Catch-up (Dispatcharr dev, PR #1242): true when any member stream's XC
     *  provider reports tv_archive=1. Defaulted so pre-catchup servers parse. */
    @SerialName("is_catchup")
    val isCatchup: Boolean = false,
    /** Max archive retention in days across member streams (server caps the
     *  playable window at 30 regardless). 0 = no archive. */
    @SerialName("catchup_days")
    val catchupDays: Int = 0,
    /** Radio flag (Dispatcharr dev 2026-10-14): copied from the source stream. */
    @SerialName("is_radio")
    val isRadio: Boolean? = null,
    /** Read-only: [isRadio] after the channel-profile override. Preferred. */
    @SerialName("effective_is_radio")
    val effectiveIsRadio: Boolean? = null,
    /*
     * GH #160 / Apple #97: Dispatcharr's ChannelSerializer returns the raw
     * provider columns (name, channel_number, logo_id, channel_group_id,
     * tvg_id) next to `effective_*` fields that coalesce the user's
     * ChannelOverride over them. Its own M3U and XC outputs render the
     * effective values, so Direct Connect read the raw provider value of an
     * auto-synced channel where M3U showed the override. All nullable so
     * servers without overrides still parse; the accessors below fall back
     * to the raw column.
     */
    @SerialName("effective_name")
    val effectiveName: String? = null,
    @SerialName("effective_channel_number")
    val effectiveChannelNumber: Double? = null,
    @SerialName("effective_logo_id")
    val effectiveLogoId: Int? = null,
    @SerialName("effective_channel_group_id")
    val effectiveChannelGroupId: Int? = null,
    @SerialName("effective_tvg_id")
    val effectiveTvgId: String? = null,
) {
    /** Channel-level values with the user's override applied (GH #160). */
    val displayName: String get() = effectiveName?.takeIf { it.isNotBlank() } ?: name
    val displayChannelNumber: Double? get() = effectiveChannelNumber ?: channelNumber
    val displayLogoId: Int? get() = effectiveLogoId ?: logoId
    val displayChannelGroupId: Int? get() = effectiveChannelGroupId ?: channelGroupId
    val displayTvgId: String? get() = effectiveTvgId?.takeIf { it.isNotBlank() } ?: tvgId

    /** effective_is_radio, falling back to is_radio on servers without it. */
    val radio: Boolean get() = effectiveIsRadio ?: isRadio ?: false
}

/**
 * One member stream of a Dispatcharr channel, from
 * GET /api/channels/channels/{channelId}/streams/ (highest-priority first).
 * [id] is the Stream pk that change_stream switches to. Quality params live in
 * [streamStats], a freeform JSON blob Dispatcharr fills from its ffmpeg probe
 * -- it is null until that source has actually been played, so the typed
 * accessors below degrade to null and the UI falls back to a name-only row.
 * Parsed as a JsonObject (not a typed class) so a number-vs-string probe field
 * can never crash deserialization.
 */
/** One Dispatcharr M3U source account (GET /api/m3u/accounts/). [id] matches a
 *  stream's m3u_account; [name] is the user-facing source name shown in Switch
 *  Stream so the user knows which M3U each alternate comes from. */
@Serializable
data class DispatcharrM3uAccount(
    val id: Int,
    val name: String? = null,
    /** Dispatcharr's built-in "custom" account (hand-added streams) is
     *  `locked`; it never carries VOD and is left out of provider filters. */
    val locked: Boolean? = null,
    @SerialName("is_active")
    val isActive: Boolean? = null,
)

/**
 * One provider relation from `/api/vod/{movies,series}/<id>/providers/` - a
 * specific M3U account's copy of a deduped VOD item, for the Version picker.
 *
 * Tolerant decode throughout: movie rows carry `stream_id`, series rows carry
 * `external_series_id` instead, `quality_info`'s shape has drifted across
 * Dispatcharr builds (object with `quality` / `resolution`, or null), so both
 * ride as raw JSON with getter accessors. The nested `m3u_account` object
 * includes the provider account's credentials under `profiles`; only id + name
 * are declared here (ignoreUnknownKeys drops the rest) and the raw payload
 * must never be logged.
 */
@Serializable
data class DispatcharrVODProviderRelation(
    /** Relation pk (NOT the stream / account id). */
    val id: Int,
    @SerialName("stream_id")
    val streamIdRaw: JsonElement? = null,
    @SerialName("container_extension")
    val containerExtension: String? = null,
    @SerialName("quality_info")
    val qualityInfo: JsonElement? = null,
    @SerialName("m3u_account")
    val m3uAccount: DispatcharrVODProviderAccount? = null,
) {
    private fun qualityField(key: String): String? =
        ((qualityInfo as? JsonObject)?.get(key) as? JsonPrimitive)?.contentOrNull
            ?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }

    /** Provider stream id as a string (movies only; absent on series rows).
     *  String-or-number tolerant, same wire variance as tmdb_id elsewhere. */
    val streamId: String?
        get() = (streamIdRaw as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    /** e.g. "4K" / "FHD" - Dispatcharr's parsed quality tag. */
    val quality: String? get() = qualityField("quality")

    /** e.g. "1920x1080"; fallback label slot when [quality] is absent. */
    val resolution: String? get() = qualityField("resolution")
}

/** The provider M3U account a VOD relation belongs to. Deliberately minimal:
 *  the wire object nests full account credentials under `profiles`, which must
 *  never be decoded or logged. */
@Serializable
data class DispatcharrVODProviderAccount(
    val id: Int,
    val name: String? = null,
)

/**
 * MEASURED stream properties for ONE provider copy, from
 * `/api/vod/movies/<id>/provider-info/?relation_id=<n>`. Dispatcharr relays the
 * upstream panel's own ffprobe output here, so these are the file's real
 * characteristics rather than the provider's advertised title.
 *
 * Every field is optional on purpose: coverage varies per provider. Measured on
 * a live server, some copies report full video + audio streams, some report
 * only a bitrate, and some report nothing at all. Whatever is missing is simply
 * not shown - the picker never guesses.
 *
 * `video` / `audio` ride as raw JSON and are read through tolerant getters
 * (same style as [DispatcharrVODProviderRelation.qualityInfo]) because they
 * routinely arrive as an EMPTY object `{}`, and a strict nested model would
 * turn that into decode noise.
 */
@Serializable
data class DispatcharrVODProviderMedia(
    @SerialName("bitrate")
    val bitrateRaw: JsonElement? = null,
    val video: JsonElement? = null,
    val audio: JsonElement? = null,
) {
    private val videoStream: JsonObject? get() = video as? JsonObject
    private val audioStream: JsonObject? get() = audio as? JsonObject

    /** Overall bitrate in kbps. Dispatcharr emits 0 for "unknown", which is
     *  not a measurement, so it reads as absent. */
    val bitrateKbps: Int?
        get() = (bitrateRaw as? JsonPrimitive)?.let { prim ->
            prim.intOrNull ?: prim.content.toDoubleOrNull()?.toInt()
        }?.takeIf { it > 0 }

    /** Real frame width / height, i.e. what the file actually is rather than
     *  what its title claims. */
    val width: Int? get() = videoStream?.intField("width")?.takeIf { it > 0 }
    val height: Int? get() = videoStream?.intField("height")?.takeIf { it > 0 }

    /** ffprobe codec names, e.g. "hevc" / "h264" and "eac3" / "aac". */
    val videoCodec: String? get() = videoStream?.stringField("codec_name")?.takeIf { it.isNotBlank() }
    val audioCodec: String? get() = audioStream?.stringField("codec_name")?.takeIf { it.isNotBlank() }
    val audioChannels: Int? get() = audioStream?.intField("channels")?.takeIf { it > 0 }

    /** True when the server reported at least one real measurement. */
    val hasAnyMeasurement: Boolean
        get() = bitrateKbps != null || width != null || videoCodec != null || audioCodec != null

    /** Measured descriptors, most significant first. Resolution comes from the
     *  actual frame size, so an upscaled "4K" file that is really 1920 wide
     *  reads as 1080p here. Absent measurements contribute nothing.
     *
     *  The wording lives in ONE place (vodMeasuredDescriptors), shared with the
     *  picker's learned-from-playback measurements so a server-described copy
     *  and a device-measured copy read identically. Server-only shape; the
     *  merged form takes the learned data as its second argument. */
    val descriptors: List<String>
        get() = vodMeasuredDescriptors(this)
}

@Serializable
data class DispatcharrChannelStream(
    val id: Int,
    val name: String? = null,
    @SerialName("m3u_account")
    val m3uAccount: Int? = null,
    @SerialName("stream_stats")
    val streamStats: JsonObject? = null,
) {
    private fun stat(key: String): String? =
        (streamStats?.get(key) as? JsonPrimitive)?.contentOrNull
            ?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }

    /** e.g. "1920x1080" (lowercase, as Dispatcharr stores it). */
    val resolution: String? get() = stat("resolution")
    val sourceFps: Double? get() = stat("source_fps")?.toDoubleOrNull()
    val videoCodec: String? get() = stat("video_codec")
    /** ffmpeg output bitrate in kbps (the "Output Bitrate" the Dispatcharr UI shows). */
    val outputBitrateKbps: Double? get() = stat("ffmpeg_output_bitrate")?.toDoubleOrNull()
    val audioCodec: String? get() = stat("audio_codec")
}

/**
 * One EPGData record from /api/epg/epgdata/. Maps the channel's epg_data_id FK
 * to the `tvg_id` that /api/epg/grid/ buckets programmes under.
 */
@Serializable
data class DispatcharrEpgData(
    val id: Int,
    @SerialName("tvg_id")
    val tvgId: String? = null,
    /** FK to the EPG source that supplied this row. GH #53 needs it twice:
     *  the source's TYPE decides whether the row carries a real broadcast
     *  identity (a "dummy" source does not), and the source's URL decides
     *  which upstream feed a given tvg-id legitimately belongs to. */
    @SerialName("epg_source")
    val epgSourceId: Int? = null,
)

/**
 * One EPG source from /api/epg/sources/. `sourceType` is 'xmltv',
 * 'schedules_direct', or 'dummy'; only active xmltv sources with an
 * http(s) URL are fetchable by the app. `hasChannels` is a server-side
 * annotation (does any channel's EPGData point at this source); it is
 * nullable because older Dispatcharr builds may not include it.
 */
@Serializable
data class DispatcharrEpgSource(
    val id: Int,
    val name: String? = null,
    @SerialName("source_type")
    val sourceType: String? = null,
    val url: String? = null,
    @SerialName("is_active")
    val isActive: Boolean = true,
    @SerialName("has_channels")
    val hasChannels: Boolean? = null,
    /**
     * "Time when this source was last successfully refreshed" (Dispatcharr's
     * own field doc). A refresh replaces that source's programs wholesale, so
     * this is the ONLY server-side signal that the cached guide is out of
     * date: ProgramData itself carries no updated_at. Drives the EPG source
     * fingerprint in PlaylistRepository. Null on dummy sources, which never
     * refresh.
     */
    @SerialName("updated_at")
    val updatedAt: String? = null,
)

@Serializable
data class EpgGridResponse(
    val data: List<DispatcharrEpgEntry>,
)

@Serializable
data class VODMoviesPage(
    val count: Int,
    val next: String?,
    val results: List<DispatcharrVODMovie>,
)

@Serializable
data class VODSeriesPage(
    val count: Int,
    val next: String?,
    val results: List<DispatcharrVODSeries>,
)

@Serializable
data class VODEpisodesPage(
    val count: Int,
    val next: String?,
    val results: List<DispatcharrVODEpisode>,
)

/** Paginated `/episodes/` shape, decoded from the stream (GH #87). */
@Serializable
internal data class VODEpisodesPageDto(
    val count: Int? = null,
    val next: String? = null,
    val results: List<DispatcharrVODEpisode> = emptyList(),
)

/**
 * GH #87: the slim replacement for `custom_properties: JsonObject` on VOD
 * models. Only the keys the app reads are declared; `ignoreUnknownKeys`
 * makes the parser skip everything else (the nested `episodes` dict, TMDB
 * blobs) without allocating it. Getters keep the JsonObject-era call shape.
 */
@Serializable
data class VODCustomProps(
    val plot: JsonElement? = null,
    val description: JsonElement? = null,
    val cast: JsonElement? = null,
    val actors: JsonElement? = null,
    val director: JsonElement? = null,
    val crew: JsonElement? = null,
    val country: JsonElement? = null,
    val genre: JsonElement? = null,
    @SerialName("youtube_trailer") val youtubeTrailer: JsonElement? = null,
    @SerialName("backdrop_path") val backdropPath: JsonElement? = null,
    @SerialName("movie_image") val movieImage: JsonElement? = null,
    val cover: JsonElement? = null,
    val image: JsonElement? = null,
    /** Series provider-info nests the air / release date here, in any of
     *  three spellings depending on the upstream panel. */
    @SerialName("release_date") val releaseDateSnake: JsonElement? = null,
    @SerialName("releaseDate") val releaseDateCamel: JsonElement? = null,
    @SerialName("first_air_date") val firstAirDate: JsonElement? = null,
) {
    operator fun get(name: String): JsonElement? = when (name) {
        "plot" -> plot
        "description" -> description
        "cast" -> cast
        "actors" -> actors
        "director" -> director
        "crew" -> crew
        "country" -> country
        "genre" -> genre
        "youtube_trailer" -> youtubeTrailer
        "backdrop_path" -> backdropPath
        "movie_image" -> movieImage
        "cover" -> cover
        "image" -> image
        "release_date" -> releaseDateSnake
        "releaseDate" -> releaseDateCamel
        "first_air_date" -> firstAirDate
        else -> null
    }

    fun stringField(name: String): String? =
        (get(name) as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
}

/**
 * Ceiling (in the raw `duration_secs` units) under which a VOD runtime is read
 * as MINUTES rather than seconds. See [resolveDurationSeconds].
 */
private const val MINUTES_LIKE_DURATION_CEILING = 600

/**
 * Normalize a VOD runtime to SECONDS.
 *
 * `duration_secs` is documented as seconds, but Dispatcharr copies whatever the
 * upstream panel put under that key straight into the column
 * (apps/vod/tasks.py extract_duration_from_data only multiplies by 60 when the
 * value arrives under the separate `duration` key), so a panel that stores
 * MINUTES in `duration_secs` poisons it: "3000 Miles to Graceland" (125 min)
 * landed as 125 and the detail meta line rendered "2m".
 *
 * Resolution order matches the iOS side: an unambiguous "HH:MM:SS" / "MM:SS"
 * `duration` string wins (iOS reads that field for XC episodes,
 * VODService.swift:449), then the raw int. A raw int at or below
 * [MINUTES_LIKE_DURATION_CEILING] is read as minutes: no movie or episode in a
 * VOD library runs under 10 minutes, while every mis-united feature film lands
 * in the 40-240 band, so the heuristic cannot misfire on real content.
 */
internal fun resolveDurationSeconds(rawSecs: Int?, durationField: JsonElement?): Int? {
    hmsDurationSeconds(durationField)?.let { return it }
    val raw = rawSecs?.takeIf { it > 0 } ?: return null
    return if (raw <= MINUTES_LIKE_DURATION_CEILING) raw * 60 else raw
}

/** "01:45:00" / "45:00" to seconds. Null for anything without a ':' separator
 *  (a bare number is the ambiguous shape [resolveDurationSeconds] handles). */
private fun hmsDurationSeconds(el: JsonElement?): Int? {
    val text = (el as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim() ?: return null
    if (!text.contains(':')) return null
    val parts = text.split(':').map { it.trim().toIntOrNull() ?: return null }
    val secs = when (parts.size) {
        3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
        2 -> parts[0] * 60 + parts[1]
        else -> return null
    }
    return secs.takeIf { it > 0 }
}

@Serializable
data class DispatcharrVODEpisode(
    val id: Int,
    val uuid: String = "",
    val title: String = "",
    val name: String? = null,
    @SerialName("season_number")
    val seasonNumber: Int? = null,
    @SerialName("episode_number")
    val episodeNumber: Int? = null,
    val plot: String? = null,
    val overview: String? = null,
    val description: String? = null,
    @SerialName("air_date")
    val airDate: String? = null,
    val rating: String? = null,
    @SerialName("duration_secs")
    val durationSecs: Int? = null,
    /** "HH:MM:SS" runtime some panels send next to `duration_secs` (the XC
     *  shim emits both, apps/output/views.py:2853). JsonElement? because the
     *  unified-content endpoint aliases a raw seconds Int to the same key. */
    val duration: JsonElement? = null,
    @SerialName("tmdb_id")
    val tmdbId: String? = null,
    @SerialName("imdb_id")
    val imdbId: String? = null,
    @SerialName("custom_properties")
    @Serializable(with = VODCustomPropsLenientSerializer::class)
    val customProperties: VODCustomProps? = null,
    val streams: List<DispatcharrVODStreamOption> = emptyList(),
    /** Episode still as series provider-info sends it (top level, already a
     *  proxied URL); the episodes listing carries it in custom_properties. */
    @SerialName("movie_image")
    val movieImage: String? = null,
) {
    val displayName: String get() = title.ifBlank { name.orEmpty() }
    /** Runtime in SECONDS; see [resolveDurationSeconds]. */
    val durationSeconds: Int? get() = resolveDurationSeconds(durationSecs, duration)
    /** Mirrors iOS DispatcharrVODEpisode plot resolution (StreamingAPIs line 3701):
     *  prefer `description`, fall back to `plot`, then `overview`. */
    val effectivePlot: String? get() = description ?: plot ?: overview
    val firstStreamId: Int? get() = streams.firstOrNull()?.streamId

    /** Episode still / thumbnail from custom_properties. Dispatcharr stores
     *  the upstream-provider thumbnail under `movie_image`; some forks use
     *  `cover` or `image` instead. iOS VODService treats movie_image as the
     *  preferred slot. Fallback chain matches that. */
    val stillImageUrl: String?
        get() = customProperties?.stringField("movie_image")
            ?: customProperties?.stringField("cover")
            ?: customProperties?.stringField("image")
            ?: movieImage?.takeIf { it.isNotBlank() }

    /** Per-episode director from custom_properties.crew (TMDB-derived). */
    val crew: String?
        get() = customProperties?.stringField("crew")
}

/**
 * Response shape for `/api/vod/movies/<id>/provider-info/` and
 * `/api/vod/series/<id>/provider-info/`. Dispatcharr emits a slightly
 * different flatten for movies vs. series (movie endpoint hoists everything
 * onto the root, series endpoint keeps the rich blob nested under
 * `custom_properties`), so we accept BOTH shapes here and let the getter
 * helpers resolve to the right field regardless of which endpoint produced
 * the payload. Mirrors iOS DispatcharrVODMovieProviderInfo +
 * DispatcharrVODSeriesProviderInfo (StreamingAPIs.swift 3504-3637).
 *
 * Every field is optional + tolerant, an older or forked Dispatcharr build
 * that omits any of them still decodes the rest.
 */
@Serializable
data class DispatcharrVODProviderInfo(
    val description: String? = null,
    val plot: String? = null,
    val overview: String? = null,
    val name: String? = null,
    val year: Int? = null,
    @SerialName("release_date")
    val releaseDate: String? = null,
    val genre: String? = null,
    // v0.26.0: director/actors/cast may arrive as a JSON ARRAY (["A","B"])
    // instead of a string. A typed String? throws SerializationException on the
    // array shape, which nukes the WHOLE provider-info decode (response.body()
    // in getMovie/SeriesProviderInfo has no per-field tolerance) so every field
    // would vanish. JsonElement? accepts both; the effective* getters join
    // arrays via flexString(). Mirrors iOS decodeFlexibleString (4ba8d1aaf).
    val director: JsonElement? = null,
    val actors: JsonElement? = null,
    val cast: JsonElement? = null,
    val country: String? = null,
    val rating: String? = null,
    @SerialName("tmdb_id")
    val tmdbId: String? = null,
    @SerialName("imdb_id")
    val imdbId: String? = null,
    @SerialName("youtube_trailer")
    // Usually a scalar key string; tolerate an array shape for safety.
    val youtubeTrailer: JsonElement? = null,
    @SerialName("duration_secs")
    val durationSecs: Int? = null,
    /** See DispatcharrVODEpisode.duration. */
    val duration: JsonElement? = null,
    val age: String? = null,
    @SerialName("backdrop_path")
    val backdropPath: JsonElement? = null,
    val cover: JsonElement? = null,
    @SerialName("cover_big")
    val coverBig: String? = null,
    @SerialName("movie_image")
    val movieImage: String? = null,
    @SerialName("custom_properties")
    @Serializable(with = VODCustomPropsLenientSerializer::class)
    val customProperties: VODCustomProps? = null,
    /** Series provider-info only: every episode this provider carries, keyed
     *  by season number (Dispatcharr `include_episodes`, on by default; see
     *  apps/vod/api_views.py series provider_info). Decoded into the slim
     *  episode model from the stream. Used when /api/vod/episodes/ comes back
     *  empty (PR 92 parity). */
    @Serializable(with = EpisodesBySeasonLenientSerializer::class)
    val episodes: Map<String, List<DispatcharrVODEpisode>>? = null,
) {
    /** [episodes] flattened in season / episode order, or empty. */
    val embeddedEpisodes: List<DispatcharrVODEpisode>
        get() = episodes.orEmpty().values.flatten()
            .sortedWith(compareBy({ it.seasonNumber ?: 0 }, { it.episodeNumber ?: 0 }))

    /** Runtime in SECONDS; see [resolveDurationSeconds]. */
    val durationSeconds: Int? get() = resolveDurationSeconds(durationSecs, duration)

    /** Plot copy. Movies set `plot` at root, series nest it as `description`.
     *  Episodes occasionally use `overview`. */
    val effectivePlot: String?
        get() = plot?.takeIf { it.isNotBlank() }
            ?: description?.takeIf { it.isNotBlank() }
            ?: customProperties?.stringField("plot")
            ?: customProperties?.stringField("description")
            ?: overview?.takeIf { it.isNotBlank() }

    val effectiveCast: String?
        get() = (cast.flexString() ?: actors.flexString())
            ?: customProperties?.stringField("cast")
            ?: customProperties?.stringField("actors")

    val effectiveDirector: String?
        get() = director.flexString()
            ?: customProperties?.stringField("director")

    val effectiveCountry: String?
        get() = country?.takeIf { it.isNotBlank() }
            ?: customProperties?.stringField("country")

    val effectiveGenre: String?
        get() = genre?.takeIf { it.isNotBlank() }
            ?: customProperties?.stringField("genre")

    /** Release date for a movie, first-air date for a series. The movie
     *  endpoint hoists `release_date`; the series endpoint nests it (and
     *  spells it three different ways depending on the upstream panel). */
    val effectiveReleaseDate: String?
        get() = releaseDate?.takeIf { it.isNotBlank() }
            ?: customProperties?.stringField("release_date")
            ?: customProperties?.stringField("releaseDate")
            ?: customProperties?.stringField("first_air_date")

    val effectiveTrailer: String?
        get() = youtubeTrailer.flexString()
            ?: customProperties?.stringField("youtube_trailer")

    /** Backdrop URL. Dispatcharr stores backdrops as an array of strings;
     *  forked builds sometimes send a scalar string. We accept both and
     *  return the first non-blank entry. iOS VODService uses the same
     *  preference order. */
    val backdropUrl: String?
        get() {
            val direct = pickBackdrop(backdropPath)
            if (direct != null) return direct
            return pickBackdrop(customProperties?.get("backdrop_path"))
        }

    /** Poster fallback chain, movieImage > coverBig > cover (string-shaped).
     *  When `cover` is a JsonObject (the series endpoint shape) we read its
     *  `url` field instead. */
    val posterUrl: String?
        get() {
            movieImage?.takeIf { it.isNotBlank() }?.let { return it }
            coverBig?.takeIf { it.isNotBlank() }?.let { return it }
            cover?.let { c ->
                if (c is JsonPrimitive && c.isString) return c.content
                if (c is JsonObject) c.stringField("url")?.let { return it }
            }
            return null
        }

    private fun pickBackdrop(element: JsonElement?): String? {
        if (element == null) return null
        if (element is JsonPrimitive && element.isString) {
            return element.content.takeIf { it.isNotBlank() }
        }
        if (element is JsonArray) {
            for (item in element) {
                if (item is JsonPrimitive && item.isString) {
                    val s = item.content
                    if (s.isNotBlank()) return s
                }
            }
        }
        return null
    }
}

/**
 * One row of a VOD category's `m3u_accounts` join table: which M3U account
 * the category came from and whether the admin left it enabled there.
 */
@Serializable
data class DispatcharrVODCategoryRelation(
    val category: Int,
    @SerialName("m3u_account")
    val m3uAccount: Int,
    val enabled: Boolean = true,
)

/**
 * One row from `/api/vod/categories/`. `categoryType` is "movie" or
 * "series"; per-account enablement rides in [m3uAccounts]. The On Demand
 * group filter joins these against each item's
 * `custom_properties.category_id`.
 */
@Serializable
data class DispatcharrVODCategory(
    val id: Int,
    val name: String,
    @SerialName("category_type")
    val categoryType: String = "movie",
    @SerialName("m3u_accounts")
    val m3uAccounts: List<DispatcharrVODCategoryRelation> = emptyList(),
) {
    /** A category the admin disabled on EVERY account shouldn't be offered
     *  as a group; an empty join list (older builds) counts as enabled. */
    val enabledOnAnyAccount: Boolean get() = m3uAccounts.isEmpty() || m3uAccounts.any { it.enabled }
}

@Serializable
data class DispatcharrVODSeries(
    val id: Int,
    val uuid: String = "",
    val name: String = "",
    val title: String? = null,
    val plot: String? = null,
    val genre: String? = null,
    val rating: String? = null,
    val year: Int? = null,
    @SerialName("tmdb_id")
    val tmdbId: String? = null,
    @SerialName("imdb_id")
    val imdbId: String? = null,
    val logo: DispatcharrVODLogo? = null,
    /** Server-side group name (e.g. "K-Drama", "Latino", "Stand-Up"). Populated
     *  by OnDemandViewModel from the Xtream get_series_categories id->name
     *  lookup, or (Dispatcharr Direct Connect) from the /api/vod/categories/
     *  join on [vodCategoryId]. Drives the per-group hide filter exposed via
     *  ManageGroupsSheet on the Series tab. Mirrors iOS VODSeries.categoryName. */
    val categoryName: String? = null,
    /** Raw `custom_properties` blob. The list endpoint hides the item's
     *  category here (`category_id`), not at the top level, so the object is
     *  kept raw and read lazily via [vodCategoryId]. */
    @SerialName("custom_properties")
    @Serializable(with = JsonObjectOrStringSerializer::class)
    val customPropertiesRaw: JsonObject? = null,
) {
    val displayName: String get() = name.ifBlank { title.orEmpty() }
    val posterUrl: String? get() = logo?.url

    /** `custom_properties.category_id`, Int-or-String tolerant (same wire
     *  variance as DispatcharrProgramDetail's tmdb_id). */
    val vodCategoryId: String?
        get() = (customPropertiesRaw?.get("category_id") as? JsonPrimitive)
            ?.contentOrNull?.takeIf { it.isNotBlank() }
}

@Serializable
data class DispatcharrVODMovie(
    val id: Int,
    val uuid: String,
    val title: String = "",
    val name: String? = null,
    val plot: String? = null,
    val genre: String? = null,
    val rating: String? = null,
    val year: Int? = null,
    @SerialName("duration_secs")
    val durationSecs: Int? = null,
    /** See DispatcharrVODEpisode.duration. */
    val duration: JsonElement? = null,
    @SerialName("tmdb_id")
    val tmdbId: String? = null,
    @SerialName("imdb_id")
    val imdbId: String? = null,
    /** YouTube trailer key/URL. Populated for XC movies by toMovie() (the XC
     *  list endpoint carries it in v0.26.0); native Dispatcharr movies surface
     *  the trailer via provider-info.effectiveTrailer, so this stays null for
     *  them. Defaulted + nullable so the list decode is unaffected. */
    @SerialName("youtube_trailer")
    val youtubeTrailer: String? = null,
    val logo: DispatcharrVODLogo? = null,
    val streams: List<DispatcharrVODStreamOption> = emptyList(),
    /** Server-side group name. See DispatcharrVODSeries.categoryName. */
    val categoryName: String? = null,
    /** Raw `custom_properties` blob; see DispatcharrVODSeries.customPropertiesRaw. */
    @SerialName("custom_properties")
    @Serializable(with = JsonObjectOrStringSerializer::class)
    val customPropertiesRaw: JsonObject? = null,
) {
    val displayName: String get() = title.ifBlank { name.orEmpty() }
    val posterUrl: String? get() = logo?.url
    val firstStreamId: Int? get() = streams.firstOrNull()?.streamId
    /** Runtime in SECONDS; see [resolveDurationSeconds]. */
    val durationSeconds: Int? get() = resolveDurationSeconds(durationSecs, duration)

    /** `custom_properties.category_id`, Int-or-String tolerant.
     *  See DispatcharrVODSeries.vodCategoryId. */
    val vodCategoryId: String?
        get() = (customPropertiesRaw?.get("category_id") as? JsonPrimitive)
            ?.contentOrNull?.takeIf { it.isNotBlank() }
}

@Serializable
data class DispatcharrVODLogo(
    val url: String? = null,
    @SerialName("cache_url")
    val cacheUrl: String? = null,
)

@Serializable
data class DispatcharrVODStreamOption(
    @SerialName("stream_id")
    val streamId: Int? = null,
    @SerialName("provider_id")
    val providerId: Int? = null,
)

/**
 * Server-reported recording shape from `/api/channels/recordings/`. Wire shape
 * matches iOS `DispatcharrAPI.Recording` (StreamingAPIs.swift:2246), only
 * `id`, `channel`, `start_time`, `end_time`, and `custom_properties` come back
 * at the top level. **Everything else (status, title, description, file size,
 * comskip flag) lives inside `custom_properties`**, and titles emitted by the
 * server-side scheduler are nested one level deeper under
 * `custom_properties.program.{title,description}`.
 *
 * Earlier Android revisions read `status` from a hypothetical top-level field,
 * which always decoded as null, that left every server recording in the
 * `Unknown` status bucket so it never matched the default Scheduled filter.
 * Re-aligning the getters with iOS (lines 2296-2316).
 */
@Serializable
data class DispatcharrRecording(
    val id: Int,
    val channel: Int? = null,
    @SerialName("start_time")
    val startTime: String,
    @SerialName("end_time")
    val endTime: String,
    @SerialName("task_id")
    val taskId: String? = null,
    @SerialName("custom_properties")
    val customProperties: JsonObject? = null,
    // Possible TOP-LEVEL program-id foreign keys. The wire shape varies by
    // Dispatcharr build / how the recording was created: some rows carry an
    // integer FK to the EPG programme at the top level, under one of several
    // names. They are NOT inside custom_properties. We have to declare each
    // explicitly because the decoder runs with ignoreUnknownKeys=true, so an
    // undeclared field would be silently dropped before we could read it. Any
    // that the server omits decode as null. The first non-null one (plus the
    // nested custom_properties.program.id fallback) drives [programId], which
    // the DVR tab feeds to getProgramDetail to resolve a completed
    // recording's category. Stored as JsonElement for Int-or-String tolerance.
    @SerialName("program")
    val programField: JsonElement? = null,
    @SerialName("epg")
    val epgField: JsonElement? = null,
    @SerialName("epg_program")
    val epgProgramField: JsonElement? = null,
    @SerialName("program_id")
    val programIdField: JsonElement? = null,
) {
    /**
     * Resolved EPG programme id for this recording, or null when none is
     * surfaced. This is the ONLY reliable handle for fetching the
     * recording's category: /api/epg/programs/<id>/ (getProgramDetail) is the
     * single endpoint that returns the `<category>` list (the bulk list /
     * grid strip it for perf), and a finalized recording carries no category
     * field of its own anywhere in its JSON.
     *
     * Two places the id can live, checked in order:
     *  1. A TOP-LEVEL integer FK: `program`, `epg`, `epg_program`, or
     *     `program_id`. Only an int counts as an id; a `program` that arrived
     *     as a nested object is handled in (2), not here.
     *  2. The nested `custom_properties.program.id` (server-scheduled rows
     *     that embed the programme object sometimes include its id).
     *
     * Measured on a v0.27.0 server: some completed recordings expose the
     * nested program.id, others expose nothing. Rows with neither resolve
     * null and stay best-effort blank (no pill).
     */
    val programId: Int?
        get() {
            // Top-level integer FKs. A JsonObject `program` (the embedded
            // programme) is intentionally skipped here; its id is read in the
            // nested branch below.
            fun asTopLevelInt(el: JsonElement?): Int? =
                (el as? JsonPrimitive)?.let { it.intOrNull ?: it.content.toIntOrNull() }
            asTopLevelInt(programField)?.let { return it }
            asTopLevelInt(epgField)?.let { return it }
            asTopLevelInt(epgProgramField)?.let { return it }
            asTopLevelInt(programIdField)?.let { return it }
            // Nested custom_properties.program.id. Tolerate the id arriving
            // as a JSON number or a numeric string.
            val nested = customProperties?.objectField("program")
                ?.get("id") as? JsonPrimitive
            return nested?.let { it.intOrNull ?: it.content.toIntOrNull() }
        }

    /** Recording status (`scheduled`, `recording`, `in_progress`, `completed`,
     *  `stopped`, `failed`, ...). iOS reads this from custom_properties.status
     *  (line 2297); the top-level field doesn't exist on the wire. */
    val status: String?
        get() = customProperties?.stringField("status")

    /** Display title. Server-scheduled rows nest the program metadata under
     *  `custom_properties.program`; AerioTV's own createRecording call sets
     *  it as a flat key (`custom_properties.title`). Try the iOS-style nested
     *  path first, fall back to flat, matches StreamingAPIs.swift line 2308-2314. */
    val title: String
        get() {
            val program = customProperties?.objectField("program")
            return program?.stringField("title")
                ?: customProperties?.stringField("title")
                ?: ""
        }

    val description: String
        get() {
            val program = customProperties?.objectField("program")
            return program?.stringField("description")
                ?: customProperties?.stringField("description")
                ?: ""
        }

    val comskip: Boolean
        get() = customProperties?.boolField("comskip") ?: false

    val filePath: String?
        get() = customProperties?.stringField("file_path")

    val fileName: String?
        get() = customProperties?.stringField("file_name")

    /**
     * Server-provided playback URL for the recording, relative (e.g.
     * `/api/channels/recordings/<id>/file/`) or already absolute. For
     * finalized recordings this is the raw media file; the new DVR pipeline
     * also emits an HLS playlist for in-progress rows. Mirrors iOS
     * StreamingAPIs.swift line 2347-2348: prefer `output_file_url` (the
     * remuxed final file) then `file_url`. Null on older Dispatcharr builds,
     * in which case callers fall back to the constructed `/file/` path.
     */
    val fileUrl: String?
        get() = customProperties?.stringField("output_file_url")
            ?: customProperties?.stringField("file_url")

    /** Best-effort file-size lookup. Older Dispatcharr builds occasionally
     *  surface this as a flat key on the row; the new pipeline keeps it
     *  inside custom_properties. Try both. */
    val fileSize: Long?
        get() = customProperties?.longField("file_size")
            ?: customProperties?.longField("file_size_bytes")
}

private fun JsonObject.stringField(name: String): String? =
    (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.boolField(name: String): Boolean? {
    val prim = this[name] as? JsonPrimitive ?: return null
    return prim.booleanOrNull ?: prim.content.toBooleanStrictOrNull()
}

private fun JsonObject.longField(name: String): Long? {
    val prim = this[name] as? JsonPrimitive ?: return null
    return prim.longOrNull ?: prim.content.toLongOrNull()
}

/** ffprobe emits some numerics as strings ("1920") and some as floats; take
 *  either rather than dropping the measurement. */
private fun JsonObject.intField(name: String): Int? {
    val prim = this[name] as? JsonPrimitive ?: return null
    return prim.intOrNull ?: prim.content.toDoubleOrNull()?.toInt()
}

private fun JsonObject.objectField(name: String): JsonObject? =
    this[name] as? JsonObject

/**
 * v0.26.0 tolerance: a Dispatcharr field that may arrive as a JSON string
 * ("Actor A, Actor B") OR a JSON array (["Actor A","Actor B"]). Returns the
 * primitive string, or an array joined with ", ", null/blank-safe. Mirrors iOS
 * KeyedDecodingContainer.decodeFlexibleString (commit 4ba8d1aaf). Null when the
 * element is absent, JsonNull, an empty/blank/"null" string, or an array with
 * no non-blank entries.
 */
fun JsonElement?.flexString(): String? {
    val el = this ?: return null
    if (el is JsonNull) return null
    if (el is JsonPrimitive) {
        val s = el.contentOrNull?.trim()
        return s?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
    }
    if (el is JsonArray) {
        val joined = el.mapNotNull { item ->
            (item as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        }.joinToString(", ")
        return joined.takeIf { it.isNotBlank() }
    }
    return null
}

/** `custom_properties.icon`, else the first usable `custom_properties.images`
 *  entry (a string or an object with `url`). Dummy-EPG artwork (Android#132). */
internal fun customPropertiesArtwork(props: JsonObject?): String? {
    if (props == null) return null
    (props["icon"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?.takeIf { it.isNotBlank() }?.let { return it }
    val images = props["images"] as? JsonArray ?: return null
    for (el in images) {
        val url = when (el) {
            is JsonPrimitive -> el.takeIf { it.isString }?.content
            is JsonObject -> (el["url"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            else -> null
        }
        if (!url.isNullOrBlank()) return url
    }
    return null
}

@Serializable
data class DispatcharrEpgEntry(
    // `id` accepted as a JsonElement so the parser tolerates both shapes
    // Dispatcharr emits: real EPG entries carry an Int (e.g. 17284) and the
    // synthetic "Dummy EPG" channels emit a string (e.g.
    // `"dummy-custom-16444-21"`). The Int-only path feeds the
    // /api/epg/programs/<id>/ lazy-category lookup; the string path stays
    // unsupported by detail fetch (no integer to address) and the EPG row
    // just renders without categories until the user picks a real EPG.
    val id: JsonElement? = null,
    @SerialName("start_time")
    val startTime: String,
    @SerialName("end_time")
    val endTime: String,
    val title: String = "",
    @SerialName("sub_title")
    val subTitle: String? = null,
    val description: String = "",
    @SerialName("tvg_id")
    val tvgId: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    @SerialName("is_new")
    val isNew: Boolean = false,
    @SerialName("is_live")
    val isLive: Boolean = false,
    @SerialName("is_premiere")
    val isPremiere: Boolean = false,
    @SerialName("is_finale")
    val isFinale: Boolean = false,
    // Dispatcharr's bulk-grid serializer does not emit this today (only the
    // per-program detail endpoint does - apps/epg/serializers.py puts
    // is_previously_shown on ProgramDetailSerializer, not the slim
    // ProgramDataSerializer). Decoded here anyway so REPEAT pills light up
    // the moment the server adds the field, with false as the safe default.
    // Discord report (mikec79, 2026-08-19): REPEAT shows via XC's XMLTV but
    // never via Direct Connect - this is why.
    @SerialName("is_previously_shown")
    val isPreviouslyShown: Boolean = false,
    // Newer Dispatcharr builds occasionally emit a top-level `categories`
    // array on the bulk grid, accept it as a free upgrade. Falls back to
    // the per-program lazy fetch when null.
    val categories: List<String>? = null,
    /** XMLTV `<programme><icon>` when a newer grid serializer emits it. The
     *  slim grid normally strips it (only the detail endpoint has it), so this
     *  is a free upgrade, not something to rely on. */
    val icon: String? = null,
    /** Free-form program properties. Dispatcharr dummy-EPG programs
     *  (apps/output/dummy_epg.py dummy_program_to_api_dict) carry their
     *  poster here as `icon` (and possibly `images`) instead of a top-level
     *  icon (Android#132). */
    @SerialName("custom_properties")
    val customProperties: JsonObject? = null,
) {
    /** Best-effort coercion of the heterogeneous `id` field to Int. */
    val programIdInt: Int?
        get() = (id as? JsonPrimitive)?.intOrNull

    /** Program artwork: top-level icon, else custom_properties.icon, else the
     *  first usable custom_properties.images entry (string or {url}). */
    val artworkUrl: String?
        get() {
            icon?.takeIf { it.isNotBlank() }?.let { return it }
            return customPropertiesArtwork(customProperties)
        }
}

/**
 * Response shape for `/api/epg/programs/<id>/`, Dispatcharr's rich-detail
 * fetch that carries the category list the bulk grid intentionally strips.
 * Mirrors iOS DispatcharrProgramDetail (StreamingAPIs.swift `getProgramDetail`,
 * line 1456). Categories are joined with comma to match the EPGProgramme
 * .category contract.
 */
@Serializable
data class DispatcharrProgramDetail(
    val id: Int? = null,
    val title: String? = null,
    val description: String? = null,
    val categories: List<String> = emptyList(),
    /** XMLTV `<programme><icon>`; the bulk grid strips it, only this detail
     *  endpoint carries it. */
    val icon: String? = null,
    /** XMLTV `<image>` list; first non-blank url is the candidate. */
    val images: List<DispatcharrProgramImage> = emptyList(),
    /** Absolute Schedules-Direct poster proxy URL (SD sources only). */
    @SerialName("poster_url")
    val posterUrl: String? = null,
    // tmdb_id arrives as Int or String depending on the source (iOS decodes
    // both, StreamingAPIs.swift:3085); accept any primitive shape.
    @SerialName("tmdb_id")
    val tmdbIdRaw: JsonElement? = null,
    /** Rerun flag - the detail endpoint DOES carry this today (unlike the
     *  bulk grid), so the Program Info sheet can badge REPEAT on Direct
     *  Connect (mikec79, 2026-08-19). */
    @SerialName("is_previously_shown")
    val isPreviouslyShown: Boolean = false,
    /** Free-form program properties; dummy-EPG programs keep their poster
     *  here as `icon` / `images` (Android#132, same as the grid decoder). */
    @SerialName("custom_properties")
    val customProperties: JsonObject? = null,
) {
    val tmdbId: String?
        get() = (tmdbIdRaw as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    /** Best server-provided artwork, iOS precedence (StreamingAPIs.swift:3098):
     *  poster_url > first images[].url > icon. Null when the programme carries
     *  none (the TMDB-by-title fallback then applies, if enabled). */
    val bestPosterString: String?
        get() {
            posterUrl?.takeIf { it.isNotBlank() }?.let { return it }
            images.firstNotNullOfOrNull { it.url?.takeIf(String::isNotBlank) }?.let { return it }
            icon?.takeIf { it.isNotBlank() }?.let { return it }
            return customPropertiesArtwork(customProperties)
        }
}

@Serializable
data class DispatcharrProgramImage(
    val url: String? = null,
)

/**
 * The app's default Dispatcharr User-Agent, also shown as the placeholder and
 * in the helper line of Edit Playlist > User-Agent so the user can see what
 * they are replacing.
 *
 *     AerioTV/<versionName> (Android; <Build.MODEL>)
 */
val dispatcharrDefaultUserAgent: String by lazy {
    "AerioTV/${BuildConfig.VERSION_NAME} (Android; ${android.os.Build.MODEL})"
}

/** Field name from a kotlinx.serialization "missing field" failure, searched
 *  through the cause chain (Ktor wraps it), or null. */
internal fun missingFieldName(t: Throwable): String? {
    var cur: Throwable? = t
    var depth = 0
    while (cur != null && depth < 6) {
        cur.message?.let { msg ->
            Regex("""[Ff]ields? \[?'?"?([A-Za-z0-9_]+)""").find(msg)
                ?.takeIf { msg.contains("missing", ignoreCase = true) }
                ?.let { return it.groupValues[1] }
        }
        cur = cur.cause
        depth++
    }
    return null
}

internal fun missingFieldSuffix(t: Throwable): String =
    missingFieldName(t)?.let { " (missing '$it')" } ?: ""


/**
 * PR 92 parity: Dispatcharr sometimes sends `custom_properties` as the object
 * serialized into a JSON STRING (the raw-SQL listings do for some rows). A
 * plain object decode threw and dropped the whole row or page. Strings are
 * parsed back into the object; anything unparseable becomes an empty object.
 */
internal object JsonObjectOrStringSerializer :
    kotlinx.serialization.json.JsonTransformingSerializer<JsonObject>(JsonObject.serializer()) {
    override fun transformDeserialize(element: JsonElement): JsonElement = objectOrParsedString(element)
}

internal object VODCustomPropsLenientSerializer :
    kotlinx.serialization.json.JsonTransformingSerializer<VODCustomProps>(VODCustomProps.serializer()) {
    override fun transformDeserialize(element: JsonElement): JsonElement = objectOrParsedString(element)
}

private fun objectOrParsedString(element: JsonElement): JsonElement {
    if (element is JsonObject) return element
    val text = (element as? JsonPrimitive)?.takeIf { it.isString }?.content
    val parsed = text?.let { runCatching { kotlinx.serialization.json.Json.parseToJsonElement(it) }.getOrNull() }
    return parsed as? JsonObject ?: JsonObject(emptyMap())
}

/** `episodes` as `{"<season>": [...]}`; any other shape (an empty list from
 *  an older build) decodes as an empty map instead of failing provider-info. */
internal object EpisodesBySeasonLenientSerializer :
    kotlinx.serialization.json.JsonTransformingSerializer<Map<String, List<DispatcharrVODEpisode>>>(
        kotlinx.serialization.builtins.MapSerializer(
            kotlinx.serialization.serializer<String>(),
            kotlinx.serialization.builtins.ListSerializer(DispatcharrVODEpisode.serializer()),
        ),
    ) {
    override fun transformDeserialize(element: JsonElement): JsonElement =
        if (element is JsonObject) {
            JsonObject(element.filterValues { it is kotlinx.serialization.json.JsonArray })
        } else JsonObject(emptyMap())
}


/**
 * A Dispatcharr non-2xx carrying the status and the server's own error text
 * (`detail` / `error` / `message`), when it sent one. Switch Stream and the
 * reorder save show both, worded identically to Apple.
 */
open class DispatcharrHttpFailure(val status: Int, val reason: String?) :
    Exception(if (reason.isNullOrBlank()) "HTTP $status" else "HTTP $status: $reason")

/** Switch Stream reorder: Dispatcharr answered [status] to the channel PATCH. */
class StreamOrderSaveException(status: Int, reason: String? = null) :
    DispatcharrHttpFailure(status, reason)

/**
 * The server's error text from a DRF / Dispatcharr error body: the first of
 * `detail`, `error`, `message`, else a short non-HTML raw body. Mirrors Apple
 * DispatcharrAPI.forbiddenReason so both platforms show the same words.
 */
fun dispatcharrErrorReason(body: String?): String? {
    if (body.isNullOrBlank()) return null
    val obj = runCatching {
        kotlinx.serialization.json.Json.parseToJsonElement(body) as? JsonObject
    }.getOrNull()
    if (obj != null) {
        for (key in listOf("detail", "error", "message")) {
            val v = (obj[key] as? JsonPrimitive)?.contentOrNull
            if (!v.isNullOrEmpty()) return v.take(200)
        }
    }
    val text = body.take(200).trim()
    if (text.isEmpty() || text.startsWith("<")) return null
    return text
}

/** Answer of [DispatcharrClient.getNowAiringCategories]: program id to
 *  comma-joined categories (blank = none), and how many requests it took. */
data class NowAiringSearchResult(val categories: Map<Int, String>, val requests: Int)

/** Pure parser for one page of /api/epg/programs/search/ with
 *  fields=id,custom_properties. Accepts the DRF envelope
 *  `{count, next, previous, results:[{id, custom_properties:{categories:[..]}}]}`
 *  and a flat array. custom_properties may be null or lack categories. */
object NowAiringSearchParser {
    data class Page(val categories: Map<Int, String>, val hasNext: Boolean)

    private val parser = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parse(body: String): Page {
        val root = runCatching { parser.parseToJsonElement(body) }.getOrNull() ?: return Page(emptyMap(), false)
        val (rows, hasNext) = when (root) {
            is JsonArray -> root to false
            is JsonObject -> {
                val next = root["next"] as? JsonPrimitive
                ((root["results"] as? JsonArray) ?: JsonArray(emptyList())) to
                    (next != null && next.isString && next.content.isNotBlank())
            }
            else -> JsonArray(emptyList()) to false
        }
        val out = LinkedHashMap<Int, String>()
        rows.forEach { row ->
            val o = row as? JsonObject ?: return@forEach
            val id = (o["id"] as? JsonPrimitive)?.content?.toIntOrNull() ?: return@forEach
            val cats = ((o["custom_properties"] as? JsonObject)?.get("categories") as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.trim() }
                ?.filter { it.isNotBlank() }
                .orEmpty()
            out[id] = cats.joinToString(",")
        }
        return Page(out, hasNext)
    }
}
