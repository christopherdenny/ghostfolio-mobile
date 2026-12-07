package org.applebush.portfolio.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class GhostfolioException(message: String) : IOException(message)

/**
 * Talks to one Ghostfolio server. Auth is the same flow as the HA card and the desk screen:
 * POST /api/v1/auth/anonymous {accessToken} -> authToken (a JWT), then Bearer on every call.
 */
class GhostfolioClient(private val cfg: Config) {

    private val base: HttpUrl = parseBase(cfg.baseUrl)

    @Volatile private var jwt: String? = null

    private fun url(pathAndQuery: String): HttpUrl {
        val u = (base.toString().trimEnd('/') + pathAndQuery).toHttpUrl()
        // Belt and braces: the Cloudflare headers must never go to any other host.
        if (u.host != base.host || u.port != base.port || u.scheme != base.scheme) {
            throw GhostfolioException("Refusing to send credentials to ${u.host}")
        }
        return u
    }

    private fun builder(pathAndQuery: String): Request.Builder =
        Request.Builder().url(url(pathAndQuery)).header("Accept", "application/json").apply {
            if (cfg.cfClientId.isNotBlank() && cfg.cfClientSecret.isNotBlank()) {
                header("CF-Access-Client-Id", cfg.cfClientId)
                header("CF-Access-Client-Secret", cfg.cfClientSecret)
            }
        }

    private fun execute(req: Request): Pair<Int, String> {
        HTTP.newCall(req).execute().use { resp ->
            if (resp.isRedirect) {
                val to = resp.header("Location")?.toHttpUrlOrNull()?.host ?: "another page"
                throw GhostfolioException(
                    if (to.endsWith("cloudflareaccess.com"))
                        "Cloudflare Access blocked the request (sent to its login page). " +
                            "Check the service token and the Service Auth policy."
                    else "The server redirected to $to. Check the address (http vs https, trailing path)."
                )
            }
            val body = resp.body?.string() ?: ""
            return resp.code to body
        }
    }

    private fun parse(code: Int, body: String, what: String): JsonElement {
        if (code !in 200..299) {
            throw GhostfolioException(
                when (code) {
                    401, 403 -> "Ghostfolio rejected the security token ($code)."
                    404 -> "$what not found (404). Is this a Ghostfolio server, and is it up to date?"
                    502, 503, 504 -> "Ghostfolio isn't answering ($code). Is the container up?"
                    else -> "$what failed: HTTP $code"
                }
            )
        }
        val t = body.trimStart()
        if (t.startsWith("<")) {
            throw GhostfolioException("Got a web page instead of API data. Something other than Ghostfolio answered.")
        }
        return try {
            Json.parseToJsonElement(t)
        } catch (e: Exception) {
            throw GhostfolioException("$what: unreadable response")
        }
    }

    private fun login() {
        val payload = buildJsonObject { put("accessToken", cfg.accessToken) }.toString()
        val req = builder("/api/v1/auth/anonymous")
            .post(payload.toRequestBody(JSON_TYPE))
            .build()
        val (code, body) = execute(req)
        val obj = parse(code, body, "Sign-in") as? JsonObject
        val token = (obj?.get("authToken") as? JsonPrimitive)?.content
        if (token.isNullOrBlank()) throw GhostfolioException("Sign-in response had no authToken")
        jwt = token
    }

    /** GET with the JWT; logs in on first use and once more if the JWT has expired. */
    suspend fun get(pathAndQuery: String): JsonElement = withContext(Dispatchers.IO) {
        if (jwt == null) login()
        fun call() = execute(builder(pathAndQuery).header("Authorization", "Bearer $jwt").get().build())
        var (code, body) = call()
        if (code == 401 || code == 403) {
            login()
            val retry = call()
            code = retry.first
            body = retry.second
        }
        parse(code, body, pathAndQuery.substringBefore('?'))
    }

    /** Just the HTTP status of a GET (for health checks, where the body doesn't matter). */
    suspend fun status(pathAndQuery: String): Int = withContext(Dispatchers.IO) {
        if (jwt == null) login()
        execute(builder(pathAndQuery).header("Authorization", "Bearer $jwt").get().build()).first
    }

    companion object {
        private val JSON_TYPE = "application/json".toMediaType()

        private val HTTP: OkHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)   // portfolio calculation can take several seconds
            .build()

        /** Validates the address the user typed. Plain http is only allowed to private addresses. */
        fun parseBase(raw: String): HttpUrl {
            val text = raw.trim().trimEnd('/')
            val u = text.toHttpUrlOrNull()
                ?: throw GhostfolioException("That isn't a valid address. Include http:// or https://")
            if (!u.isHttps && !isPrivateHost(u.host)) {
                throw GhostfolioException(
                    "Plain http is only allowed to LAN or Tailscale addresses. Use https:// for ${u.host}."
                )
            }
            return u
        }

        fun isPrivateHost(host: String): Boolean {
            if (host.endsWith(".ts.net")) return true   // MagicDNS: only resolves inside the tailnet
            val p = host.split('.')
            if (p.size != 4) return false
            val o = p.map { it.toIntOrNull() ?: return false }
            if (o.any { it !in 0..255 }) return false
            return o[0] == 10 ||
                o[0] == 127 ||
                (o[0] == 192 && o[1] == 168) ||
                (o[0] == 172 && o[1] in 16..31) ||
                (o[0] == 100 && o[1] in 64..127)     // Tailscale CGNAT range 100.64.0.0/10
        }
    }
}
