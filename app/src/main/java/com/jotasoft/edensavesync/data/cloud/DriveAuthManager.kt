package com.jotasoft.edensavesync.data.cloud

import android.net.Uri
import android.util.Base64
import com.jotasoft.edensavesync.data.storage.AppPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class DriveAuthManager @Inject constructor(
    private val prefs: AppPreferences,
    private val httpClient: DriveHttpClient
) {

    companion object {
        private const val OAUTH_TOKEN_URL = "https://oauth2.googleapis.com/token"
        private const val OAUTH_AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth"
        private const val DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        private const val OAUTH_TIMEOUT_MS = 180_000L
        private const val TOKEN_EXCHANGE_MAX_ATTEMPTS = 15
        private const val TOKEN_EXCHANGE_RETRY_DELAY_MS = 500L
        private const val TOKEN_REFRESH_MARGIN_MS = 60_000L
    }

    private val tokenLock = Any()

    @Volatile
    private var pendingOAuthCallback: CompletableDeferred<Uri>? = null

    fun onOAuthRedirect(uri: Uri): Boolean {
        if (uri.scheme != AppPreferences.OAUTH_REDIRECT_SCHEME) return false
        return pendingOAuthCallback?.complete(uri) ?: false
    }

    suspend fun runCustomSchemeOAuthFlow(
        onOpenBrowserUrl: (String) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val clientId = AppPreferences.DEFAULT_GOOGLE_CLIENT_ID
            val redirectUri = AppPreferences.OAUTH_REDIRECT_URI
            require(clientId.isNotBlank()) { "Client ID de Google OAuth no configurado." }

            val codeVerifier = generateCodeVerifier()
            val codeChallenge = generateCodeChallenge(codeVerifier)
            val state = generateCodeVerifier().take(32)

            pendingOAuthCallback?.cancel()
            val callbackDeferred = CompletableDeferred<Uri>()
            pendingOAuthCallback = callbackDeferred

            val authUrl = buildString {
                append(OAUTH_AUTH_URL)
                append("?client_id=").append(httpClient.urlEncode(clientId))
                append("&redirect_uri=").append(httpClient.urlEncode(redirectUri))
                append("&response_type=code")
                append("&scope=").append(httpClient.urlEncode(DRIVE_SCOPE))
                append("&access_type=offline")
                append("&prompt=consent")
                append("&code_challenge=").append(httpClient.urlEncode(codeChallenge))
                append("&code_challenge_method=S256")
                append("&state=").append(httpClient.urlEncode(state))
            }

            try {
                onOpenBrowserUrl(authUrl)

                val callbackUri = withTimeoutOrNull(OAUTH_TIMEOUT_MS) { callbackDeferred.await() }
                    ?: throw IllegalStateException("Tiempo de espera agotado esperando la autorización de Google.")

                if (callbackUri.getQueryParameter("state") != state) {
                    throw IllegalStateException("Estado OAuth inválido. Inténtalo de nuevo.")
                }

                val error = callbackUri.getQueryParameter("error")
                if (!error.isNullOrBlank()) {
                    throw IllegalStateException("Autorización fallida: $error")
                }

                val code = callbackUri.getQueryParameter("code")
                if (code.isNullOrBlank()) {
                    throw IllegalStateException("Autorización fallida: sin código")
                }

                var lastError: Throwable? = null
                for (attempt in 1..TOKEN_EXCHANGE_MAX_ATTEMPTS) {
                    val res = runCatching {
                        exchangeCodeForTokens(
                            code = code,
                            clientId = clientId,
                            clientSecret = "",
                            redirectUri = redirectUri,
                            codeVerifier = codeVerifier
                        )
                    }
                    if (res.isSuccess) {
                        lastError = null
                        break
                    }
                    val err = res.exceptionOrNull()
                    lastError = err
                    if (err is IOException) delay(TOKEN_EXCHANGE_RETRY_DELAY_MS) else break
                }
                if (lastError != null) throw lastError
            } finally {
                if (pendingOAuthCallback === callbackDeferred) {
                    pendingOAuthCallback = null
                }
            }
        }
    }

    internal fun getValidAccessToken(forceRefresh: Boolean = false): String = synchronized(tokenLock) {
        val now = System.currentTimeMillis()
        val currentToken = prefs.googleAccessToken
        val expiry = prefs.googleTokenExpiryMs
        val refreshToken = prefs.googleRefreshToken
        val clientId = prefs.googleClientId

        if (!forceRefresh && currentToken.isNotBlank()) {
            if (!canAutoRefresh() || (expiry > 0L && now < expiry - TOKEN_REFRESH_MARGIN_MS)) {
                return currentToken
            }
        }

        if (!canAutoRefresh()) {
            if (!forceRefresh && currentToken.isNotBlank()) return currentToken
            throw IllegalStateException(
                "El Access Token temporal (1 hora) ha caducado. Configura Login OAuth con Client ID + Refresh Token para que sea permanente."
            )
        }

        val params = mutableListOf(
            "client_id=${httpClient.urlEncode(clientId)}",
            "refresh_token=${httpClient.urlEncode(refreshToken)}",
            "grant_type=refresh_token"
        )
        if (prefs.googleClientSecret.isNotBlank()) {
            params.add("client_secret=${httpClient.urlEncode(prefs.googleClientSecret)}")
        }

        val response = httpClient.executeRequest(
            url = OAUTH_TOKEN_URL,
            method = "POST",
            contentType = "application/x-www-form-urlencoded",
            bodyBytes = params.joinToString("&").toByteArray(Charsets.UTF_8)
        )
        if (response.code !in 200..299) {
            throw IllegalStateException("No se pudo renovar el token de Google Drive (${response.code}): ${response.body}")
        }

        saveOAuthTokensFromResponse(response.body)
    }

    internal fun canAutoRefresh(): Boolean =
        prefs.googleRefreshToken.isNotBlank() && prefs.googleClientId.isNotBlank()

    internal fun executeWithTokenRefresh(
        action: (token: String) -> DriveHttpResponse
    ): DriveHttpResponse {
        val initialToken = getValidAccessToken(forceRefresh = false)
        val initialResponse = action(initialToken)
        if (initialResponse.code == 401 && canAutoRefresh()) {
            val refreshedToken = getValidAccessToken(forceRefresh = true)
            return action(refreshedToken)
        }
        return initialResponse
    }

    private fun exchangeCodeForTokens(
        code: String,
        clientId: String,
        clientSecret: String,
        redirectUri: String,
        codeVerifier: String
    ) {
        val bodyParams = mutableListOf(
            "code=${httpClient.urlEncode(code)}",
            "client_id=${httpClient.urlEncode(clientId)}",
            "redirect_uri=${httpClient.urlEncode(redirectUri)}",
            "grant_type=authorization_code",
            "code_verifier=${httpClient.urlEncode(codeVerifier)}"
        )
        if (clientSecret.isNotBlank()) {
            bodyParams.add("client_secret=${httpClient.urlEncode(clientSecret)}")
        }

        val response = httpClient.executeRequest(
            url = OAUTH_TOKEN_URL,
            method = "POST",
            contentType = "application/x-www-form-urlencoded",
            bodyBytes = bodyParams.joinToString("&").toByteArray(Charsets.UTF_8)
        )
        if (response.code !in 200..299) {
            throw IllegalStateException("Error al obtener token OAuth (${response.code}): ${response.body}")
        }

        prefs.googleClientId = clientId
        prefs.googleClientSecret = clientSecret
        saveOAuthTokensFromResponse(response.body)
    }

    private fun saveOAuthTokensFromResponse(responseText: String): String {
        val json = JSONObject(responseText)
        val newAccessToken = json.getString("access_token")
        val newRefreshToken = json.optString("refresh_token", "")
        val expiresIn = json.optLong("expires_in", 3500L)

        prefs.googleAccessToken = newAccessToken
        if (newRefreshToken.isNotBlank()) {
            prefs.googleRefreshToken = newRefreshToken
        }
        prefs.googleTokenExpiryMs = System.currentTimeMillis() + (expiresIn * 1000L)
        return newAccessToken
    }

    private fun generateCodeVerifier(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(
            bytes,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
    }

    private fun generateCodeChallenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.encodeToString(
            digest,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
    }
}
