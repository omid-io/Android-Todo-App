package com.example.util

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

data class CfAccountInfo(
    val id: String,
    val name: String,
    val subdomain: String?
)

data class CfExistingSetup(
    val account: CfAccountInfo,
    val databaseId: String?,
    val workerExists: Boolean,
    val workerUrl: String?
)

data class CfProvisionResult(
    val serverUrl: String,
    val apiToken: String,
    val databaseId: String,
    val reusedExisting: Boolean
)

/**
 * Self-hosted Cloudflare Worker + D1 provisioner for Android.
 * Supports:
 * 1) OAuth 2.0 + PKCE (when BuildConfig.CLOUDFLARE_OAUTH_CLIENT_ID is registered & verified)
 * 2) Direct one-time Cloudflare API Token fallback
 * Always detects existing mytasks-db / mytasks-sync resources before creating anything.
 */
object CloudflareAutoProvisioner {

    private const val CF_API_BASE = "https://api.cloudflare.com/client/v4"
    private const val CF_OAUTH_AUTH_URL = "https://dash.cloudflare.com/oauth2/auth"
    private const val CF_OAUTH_TOKEN_URL = "https://dash.cloudflare.com/oauth2/token"
    const val OAUTH_REDIRECT_URI = "mytasks://cf-oauth"

    const val DEFAULT_DB_NAME = "mytasks-db"
    const val DEFAULT_WORKER_NAME = "mytasks-sync"

    private const val PKCE_PREFS = "cf_oauth_pkce_prefs"
    private const val KEY_CODE_VERIFIER = "code_verifier"
    private const val KEY_STATE = "oauth_state"

    fun buildOAuthAuthorizationUrl(context: Context, clientId: String): String {
        val random = SecureRandom()
        val verifierBytes = ByteArray(32)
        random.nextBytes(verifierBytes)
        val verifier = Base64.encodeToString(
            verifierBytes,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        val challengeBytes = MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(Charsets.US_ASCII))
        val challenge = Base64.encodeToString(
            challengeBytes,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        val state = UUID.randomUUID().toString()

        context.getSharedPreferences(PKCE_PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_CODE_VERIFIER, verifier)
            .putString(KEY_STATE, state)
            .apply()

        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        return "$CF_OAUTH_AUTH_URL?response_type=code" +
            "&client_id=${enc(clientId)}" +
            "&redirect_uri=${enc(OAUTH_REDIRECT_URI)}" +
            "&code_challenge=${enc(challenge)}" +
            "&code_challenge_method=S256" +
            "&state=${enc(state)}"
    }

    suspend fun exchangeOAuthCode(
        context: Context,
        clientId: String,
        code: String,
        returnedState: String?
    ): Result<String> = withContext(Dispatchers.IO) {
        val p = context.getSharedPreferences(PKCE_PREFS, Context.MODE_PRIVATE)
        val expectedState = p.getString(KEY_STATE, null)
        val verifier = p.getString(KEY_CODE_VERIFIER, null)
        p.edit().clear().apply()

        if (verifier.isNullOrBlank()) {
            return@withContext Result.failure(IllegalStateException("Missing PKCE verifier"))
        }
        if (!expectedState.isNullOrBlank() && returnedState != expectedState) {
            return@withContext Result.failure(IllegalStateException("OAuth state mismatch"))
        }

        try {
            fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
            val body = "grant_type=authorization_code" +
                "&client_id=${enc(clientId)}" +
                "&code=${enc(code)}" +
                "&redirect_uri=${enc(OAUTH_REDIRECT_URI)}" +
                "&code_verifier=${enc(verifier)}"

            val conn = (URL(CF_OAUTH_TOKEN_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 15000
                readTimeout = 15000
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            }
            try {
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val text = readResponse(conn)
                if (conn.responseCode !in 200..299) {
                    return@withContext Result.failure(IllegalStateException("OAuth HTTP ${conn.responseCode}"))
                }
                val token = JSONObject(text).optString("access_token")
                if (token.isBlank()) {
                    return@withContext Result.failure(IllegalStateException("No access_token returned"))
                }
                Result.success(token)
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun discoverExistingSetup(
        cfToken: String,
        dbName: String = DEFAULT_DB_NAME,
        workerName: String = DEFAULT_WORKER_NAME
    ): Result<CfExistingSetup> = withContext(Dispatchers.IO) {
        try {
            val token = cfToken.trim()
            if (token.isBlank()) {
                return@withContext Result.failure(IllegalArgumentException("Cloudflare token is empty"))
            }

            // 1) Get first account
            val accountsJson = cfRequest("GET", "/accounts", token)
            val accountsArr = accountsJson.optJSONArray("result") ?: JSONArray()
            if (accountsArr.length() == 0) {
                return@withContext Result.failure(IllegalStateException("No Cloudflare account accessible with this token"))
            }
            val accObj = accountsArr.getJSONObject(0)
            val accountId = accObj.getString("id")
            val accountName = accObj.optString("name", "Cloudflare")

            // 2) Check workers.dev subdomain
            val subdomain = try {
                val subJson = cfRequest("GET", "/accounts/$accountId/workers/subdomain", token)
                subJson.optJSONObject("result")?.optString("subdomain")?.takeIf { it.isNotBlank() }
            } catch (_: Exception) {
                null
            }

            // 3) Check existing D1 database
            val dbsJson = cfRequest("GET", "/accounts/$accountId/d1/database", token)
            val dbsArr = dbsJson.optJSONArray("result") ?: JSONArray()
            var existingDbId: String? = null
            for (i in 0 until dbsArr.length()) {
                val db = dbsArr.getJSONObject(i)
                if (db.optString("name") == dbName) {
                    existingDbId = db.optString("uuid").takeIf { it.isNotBlank() }
                    break
                }
            }

            // 4) Check existing Worker script
            val workerExists = try {
                val scriptsJson = cfRequest("GET", "/accounts/$accountId/workers/scripts", token)
                val scriptsArr = scriptsJson.optJSONArray("result") ?: JSONArray()
                var found = false
                for (i in 0 until scriptsArr.length()) {
                    if (scriptsArr.getJSONObject(i).optString("id") == workerName) {
                        found = true
                        break
                    }
                }
                found
            } catch (_: Exception) {
                false
            }

            val workerUrl = if (workerExists && !subdomain.isNullOrBlank()) {
                "https://$workerName.$subdomain.workers.dev"
            } else {
                null
            }

            Result.success(
                CfExistingSetup(
                    account = CfAccountInfo(accountId, accountName, subdomain),
                    databaseId = existingDbId,
                    workerExists = workerExists,
                    workerUrl = workerUrl
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun provisionOrUpdate(
        context: Context,
        cfToken: String,
        existing: CfExistingSetup,
        dbName: String = DEFAULT_DB_NAME,
        workerName: String = DEFAULT_WORKER_NAME
    ): Result<CfProvisionResult> = withContext(Dispatchers.IO) {
        try {
            val token = cfToken.trim()
            val accountId = existing.account.id

            // 1) Reuse or create D1 database
            val dbId = existing.databaseId ?: run {
                val body = JSONObject().put("name", dbName)
                val created = cfRequest("POST", "/accounts/$accountId/d1/database", token, body)
                created.getJSONObject("result").getString("uuid")
            }

            // 2) Ensure we have a workers.dev subdomain
            val subdomain = existing.account.subdomain ?: run {
                val fallbackSub = "mytasks-${accountId.take(8).lowercase()}"
                try {
                    val created = cfRequest(
                        "PUT",
                        "/accounts/$accountId/workers/subdomain",
                        token,
                        JSONObject().put("subdomain", fallbackSub)
                    )
                    created.optJSONObject("result")?.optString("subdomain")?.takeIf { it.isNotBlank() }
                        ?: fallbackSub
                } catch (_: Exception) {
                    val recheck = cfRequest("GET", "/accounts/$accountId/workers/subdomain", token)
                    recheck.getJSONObject("result").getString("subdomain")
                }
            }

            // 3) Read bundled Worker JS from assets
            val workerJs = context.assets.open("mytasks-worker.js")
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }

            // 4) Generate a strong shared API_TOKEN (24 random bytes = 48 hex chars)
            val rnd = ByteArray(24)
            SecureRandom().nextBytes(rnd)
            val apiToken = rnd.joinToString("") { "%02x".format(it) }

            // 5) Upload ES module Worker with DB binding + API_TOKEN secret_text
            val metadata = JSONObject()
                .put("main_module", "worker.mjs")
                .put("compatibility_date", "2025-01-01")
                .put(
                    "bindings",
                    JSONArray()
                        .put(
                            JSONObject()
                                .put("type", "d1")
                                .put("name", "DB")
                                .put("id", dbId)
                        )
                        .put(
                            JSONObject()
                                .put("type", "secret_text")
                                .put("name", "API_TOKEN")
                                .put("text", apiToken)
                        )
                )

            uploadWorkerMultipart(
                accountId = accountId,
                workerName = workerName,
                cfToken = token,
                metadataJson = metadata.toString(),
                workerModuleJs = workerJs
            )

            // 6) Enable workers.dev route
            try {
                cfRequest(
                    "POST",
                    "/accounts/$accountId/workers/scripts/$workerName/subdomain",
                    token,
                    JSONObject().put("enabled", true)
                )
            } catch (_: Exception) {
                // Non-fatal if already enabled
            }

            val workerUrl = "https://$workerName.$subdomain.workers.dev"
            Result.success(
                CfProvisionResult(
                    serverUrl = workerUrl,
                    apiToken = apiToken,
                    databaseId = dbId,
                    reusedExisting = existing.workerExists || existing.databaseId != null
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun uploadWorkerMultipart(
        accountId: String,
        workerName: String,
        cfToken: String,
        metadataJson: String,
        workerModuleJs: String
    ) {
        val boundary = "----MyTasksBoundary${UUID.randomUUID().toString().replace("-", "")}"
        val baos = ByteArrayOutputStream()
        fun writeStr(s: String) = baos.write(s.toByteArray(Charsets.UTF_8))

        writeStr("--$boundary\r\n")
        writeStr("Content-Disposition: form-data; name=\"metadata\"\r\n")
        writeStr("Content-Type: application/json\r\n\r\n")
        writeStr(metadataJson)
        writeStr("\r\n--$boundary\r\n")
        writeStr("Content-Disposition: form-data; name=\"worker.mjs\"; filename=\"worker.mjs\"\r\n")
        writeStr("Content-Type: application/javascript+module\r\n\r\n")
        writeStr(workerModuleJs)
        writeStr("\r\n--$boundary--\r\n")

        val payload = baos.toByteArray()
        val conn = (URL("$CF_API_BASE/accounts/$accountId/workers/scripts/$workerName").openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"
            doOutput = true
            connectTimeout = 20000
            readTimeout = 30000
            setRequestProperty("Authorization", "Bearer $cfToken")
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        }
        try {
            conn.outputStream.use { it.write(payload) }
            val text = readResponse(conn)
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("Worker deploy failed (HTTP ${conn.responseCode}): ${extractCfError(text)}")
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun cfRequest(
        method: String,
        path: String,
        cfToken: String,
        body: JSONObject? = null
    ): JSONObject {
        val conn = (URL("$CF_API_BASE$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15000
            readTimeout = 20000
            setRequestProperty("Authorization", "Bearer $cfToken")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (body != null) {
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val text = readResponse(conn)
            if (conn.responseCode !in 200..299) {
                throw IllegalStateException("Cloudflare API $method $path failed (${conn.responseCode}): ${extractCfError(text)}")
            }
            val json = JSONObject(text)
            if (!json.optBoolean("success", true)) {
                throw IllegalStateException(extractCfError(text))
            }
            return json
        } finally {
            conn.disconnect()
        }
    }

    private fun readResponse(conn: HttpURLConnection): String {
        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        return stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
    }

    private fun extractCfError(raw: String): String {
        return try {
            val errs = JSONObject(raw).optJSONArray("errors")
            if (errs != null && errs.length() > 0) {
                errs.getJSONObject(0).optString("message", raw.take(200))
            } else {
                raw.take(200)
            }
        } catch (_: Exception) {
            raw.take(200)
        }
    }
}
