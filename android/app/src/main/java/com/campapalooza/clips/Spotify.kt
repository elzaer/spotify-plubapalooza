package com.campapalooza.clips

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

data class PlaylistInfo(
    val id: String,
    val name: String,
    val owner: String,
    val ownerId: String?,
    val collaborative: Boolean,
    val count: Int?,
)

data class CreatedPlaylist(val id: String, val url: String)

class SpotifyException(val status: Int, message: String) : IOException(message)

/**
 * Spotify sign-in (Authorization Code + PKCE through the browser, back via campapalooza://callback)
 * and the few Web API calls the mixer needs. Same endpoints as the web mixer (Feb 2026 Dev Mode).
 */
object Spotify {
    const val REDIRECT_URI = "campapalooza://callback"
    private const val AUTH_URL = "https://accounts.spotify.com/authorize"
    private const val TOKEN_URL = "https://accounts.spotify.com/api/token"
    private const val API = "https://api.spotify.com/v1"
    private const val SCOPES = "playlist-read-private playlist-read-collaborative playlist-modify-private playlist-modify-public"

    private val json = Json { ignoreUnknownKeys = true }
    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        if (!::prefs.isInitialized) prefs = context.applicationContext.getSharedPreferences("spotify", Context.MODE_PRIVATE)
    }

    var clientId: String
        get() = prefs.getString("client_id", "").orEmpty()
        set(v) = prefs.edit().putString("client_id", v.trim()).apply()

    val signedIn get() = prefs.getString("refresh", null) != null

    fun signOut() = prefs.edit().remove("access").remove("refresh").remove("expires").apply()

    private fun b64url(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    /** The page to open in the browser. Remembers the PKCE verifier and state for the redirect. */
    fun authorizeUri(): Uri {
        val verifier = b64url(ByteArray(64).also { SecureRandom().nextBytes(it) })
        val state = b64url(ByteArray(16).also { SecureRandom().nextBytes(it) })
        val challenge = b64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        prefs.edit().putString("verifier", verifier).putString("state", state).apply()
        return Uri.parse(AUTH_URL).buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", REDIRECT_URI)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", challenge)
            .appendQueryParameter("scope", SCOPES)
            .appendQueryParameter("state", state)
            .build()
    }

    /** Finish sign-in from campapalooza://callback?code=…&state=… */
    suspend fun handleRedirect(uri: Uri) {
        uri.getQueryParameter("error")?.let { throw IOException("Spotify sign-in refused: $it") }
        val code = uri.getQueryParameter("code") ?: throw IOException("Spotify sign-in didn't return a code.")
        if (uri.getQueryParameter("state") != prefs.getString("state", null)) {
            throw IOException("Sign-in check didn't match. Please try again.")
        }
        tokenRequest(
            "grant_type" to "authorization_code",
            "code" to code,
            "redirect_uri" to REDIRECT_URI,
            "code_verifier" to prefs.getString("verifier", "").orEmpty(),
        )
    }

    private suspend fun tokenRequest(vararg form: Pair<String, String>) = withContext(Dispatchers.IO) {
        val body = (listOf("client_id" to clientId) + form)
            .joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, "UTF-8")}" }
        val c = URL(TOKEN_URL).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 20_000; c.readTimeout = 30_000
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        c.outputStream.use { it.write(body.toByteArray()) }
        val ok = c.responseCode in 200..299
        val text = (if (ok) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        val o = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
        if (!ok || o == null) {
            val msg = o?.get("error_description")?.jsonPrimitive?.contentOrNull ?: o?.get("error")?.jsonPrimitive?.contentOrNull ?: "HTTP ${c.responseCode}"
            throw SpotifyException(c.responseCode, "Spotify token error: $msg")
        }
        val e = prefs.edit()
            .putString("access", o["access_token"]!!.jsonPrimitive.content)
            .putLong("expires", System.currentTimeMillis() + ((o["expires_in"]?.jsonPrimitive?.longOrNull ?: 3600) - 60) * 1000)
        o["refresh_token"]?.jsonPrimitive?.contentOrNull?.let { e.putString("refresh", it) }
        e.apply()
    }

    private suspend fun accessToken(): String {
        if (System.currentTimeMillis() > prefs.getLong("expires", 0)) {
            val refresh = prefs.getString("refresh", null) ?: throw SpotifyException(401, "Not signed in to Spotify.")
            tokenRequest("grant_type" to "refresh_token", "refresh_token" to refresh)
        }
        return prefs.getString("access", "").orEmpty()
    }

    private suspend fun api(path: String, method: String = "GET", body: JsonElement? = null): JsonElement {
        val url = if (path.startsWith("http")) path else API + path
        for (attempt in 1..5) {
            val token = accessToken()
            val result = withContext(Dispatchers.IO) {
                val c = URL(url).openConnection() as HttpURLConnection
                c.requestMethod = method
                c.connectTimeout = 20_000; c.readTimeout = 30_000
                c.setRequestProperty("Authorization", "Bearer $token")
                if (body != null) {
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json")
                    c.outputStream.use { it.write(body.toString().toByteArray()) }
                }
                val code = c.responseCode
                val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                Triple(code, text, c.getHeaderField("Retry-After"))
            }
            val (code, text, retryAfter) = result
            when {
                code in 200..299 -> return if (text.isBlank()) JsonNull else json.parseToJsonElement(text)
                code == 401 && attempt == 1 -> prefs.edit().putLong("expires", 0).apply() // refresh and retry once
                code == 429 || code >= 500 -> delay(((retryAfter?.toLongOrNull() ?: 2L) * 1000).coerceAtMost(30_000))
                else -> {
                    val msg = runCatching {
                        json.parseToJsonElement(text).jsonObject["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
                    }.getOrNull() ?: "HTTP $code"
                    throw SpotifyException(code, "Spotify $code on ${path.removePrefix(API)}: $msg")
                }
            }
        }
        throw IOException("Spotify kept failing on $path. Check your connection and try again.")
    }

    private suspend fun pageAll(first: String): List<JsonElement> {
        val items = mutableListOf<JsonElement>()
        var next: String? = first
        while (next != null) {
            val page = api(next).jsonObject
            items += page["items"]?.jsonArray.orEmpty()
            next = page["next"]?.jsonPrimitive?.contentOrNull
        }
        return items
    }

    private fun JsonElement?.str(key: String) = (this as? JsonObject)?.get(key)?.jsonPrimitive?.contentOrNull

    suspend fun me(): Pair<String, String> {
        val o = api("/me").jsonObject
        val id = o.str("id").orEmpty()
        return id to (o.str("display_name") ?: id)
    }

    private fun playlistInfo(p: JsonObject): PlaylistInfo {
        val owner = p["owner"] as? JsonObject
        val count = ((p["items"] ?: p["tracks"]) as? JsonObject)?.get("total")?.jsonPrimitive?.intOrNull
        return PlaylistInfo(
            id = p.str("id").orEmpty(),
            name = p.str("name").orEmpty(),
            owner = owner.str("display_name") ?: owner.str("id") ?: "?",
            ownerId = owner.str("id"),
            collaborative = p["collaborative"]?.jsonPrimitive?.booleanOrNull ?: false,
            count = count,
        )
    }

    suspend fun myPlaylists(): List<PlaylistInfo> =
        pageAll("/me/playlists?limit=50").mapNotNull { (it as? JsonObject)?.let(::playlistInfo) }

    suspend fun playlist(id: String): PlaylistInfo =
        playlistInfo(api("/playlists/$id?fields=id,name,collaborative,owner(id,display_name)").jsonObject)

    /** Music tracks in a playlist; local files, podcasts and unavailable items are skipped (and counted). */
    suspend fun playlistTracks(id: String): Pair<List<Track>, Int> {
        var skipped = 0
        val tracks = pageAll("/playlists/$id/items?limit=50").mapNotNull { e ->
            val t = ((e as? JsonObject)?.get("item") ?: (e as? JsonObject)?.get("track")) as? JsonObject
            val isLocal = t?.get("is_local")?.jsonPrimitive?.booleanOrNull ?: false
            if (t == null || t.str("type") != "track" || isLocal || t.str("id") == null) {
                skipped++; return@mapNotNull null
            }
            Track(
                id = t.str("id"),
                uri = t.str("uri").orEmpty(),
                name = t.str("name").orEmpty(),
                artists = (t["artists"] as? JsonArray).orEmpty().map { a -> Artist(a.str("id"), a.str("name").orEmpty()) },
                isrc = (t["external_ids"] as? JsonObject).str("isrc"),
                durationMs = t["duration_ms"]?.jsonPrimitive?.longOrNull ?: 0,
            )
        }
        return tracks to skipped
    }

    suspend fun createPlaylist(name: String, description: String): CreatedPlaylist {
        val o = api("/me/playlists", "POST", buildJsonObject {
            put("name", name); put("description", description); put("public", false)
        }).jsonObject
        val id = o.str("id").orEmpty()
        val url = (o["external_urls"] as? JsonObject).str("spotify") ?: "https://open.spotify.com/playlist/$id"
        return CreatedPlaylist(id, url)
    }

    /** Adds in order, 100 per request. */
    suspend fun addTracks(playlistId: String, uris: List<String>, progress: (Int, Int) -> Unit) {
        uris.chunked(100).forEachIndexed { i, chunk ->
            api("/playlists/$playlistId/items", "POST", buildJsonObject {
                put("uris", buildJsonArray { chunk.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
            })
            progress(minOf((i + 1) * 100, uris.size), uris.size)
        }
    }

    /** Accepts a playlist link, a spotify:playlist: URI or a bare 22-character ID. */
    fun parsePlaylistId(input: String): String? {
        val s = input.trim()
        Regex("playlist[/:]([A-Za-z0-9]{22})").find(s)?.let { return it.groupValues[1] }
        return s.takeIf { Regex("[A-Za-z0-9]{22}").matches(it) }
    }
}
