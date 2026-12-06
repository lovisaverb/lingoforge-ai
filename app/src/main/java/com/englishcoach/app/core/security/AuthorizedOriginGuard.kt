package com.englishcoach.app.core.security

import com.englishcoach.app.core.model.DataCategory
import com.englishcoach.app.core.model.ProviderId
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import java.util.concurrent.TimeUnit

data class OriginSpec(
    val scheme: String,
    val host: String,
    val port: Int
) {
    fun matches(url: HttpUrl): Boolean =
        url.scheme.equals(scheme, ignoreCase = true) &&
            url.host.equals(host, ignoreCase = true) &&
            url.port == port
}

class OriginAuthorizationException(message: String) : IOException(message)
class RedirectBlockedException(val code: Int, val location: String?) :
    IOException("Blocked redirect HTTP $code to ${location ?: "unknown"}")

interface ProviderConsentChecker {
    fun isAuthorized(provider: ProviderId, category: DataCategory): Boolean
}

class AuthorizedOriginGuard private constructor(
    private val customOriginProvider: () -> OriginSpec?,
    private val allowCustomCleartextProvider: () -> Boolean,
    private val testOriginOverrides: Map<ProviderId, List<OriginSpec>>
) {
    constructor(
        customOriginProvider: () -> OriginSpec? = { null },
        allowCustomCleartextProvider: () -> Boolean = { false }
    ) : this(customOriginProvider, allowCustomCleartextProvider, emptyMap())

    companion object {
        internal fun forTest(
            testOriginOverrides: Map<ProviderId, List<OriginSpec>> = emptyMap(),
            customOriginProvider: () -> OriginSpec? = { null },
            allowCustomCleartextProvider: () -> Boolean = { false }
        ): AuthorizedOriginGuard = AuthorizedOriginGuard(
            customOriginProvider = customOriginProvider,
            allowCustomCleartextProvider = allowCustomCleartextProvider,
            testOriginOverrides = testOriginOverrides
        )
    }

    private val pinnedOrigins: Map<ProviderId, List<OriginSpec>> = mapOf(
        ProviderId.GEMINI to listOf(OriginSpec("https", "generativelanguage.googleapis.com", 443)),
        ProviderId.OPENAI to listOf(OriginSpec("https", "api.openai.com", 443)),
        ProviderId.ANTHROPIC to listOf(OriginSpec("https", "api.anthropic.com", 443)),
        ProviderId.KIMI to listOf(
            OriginSpec("https", "api.moonshot.cn", 443),
            OriginSpec("https", "api.moonshot.ai", 443)
        ),
        ProviderId.DEEPSEEK to listOf(OriginSpec("https", "api.deepseek.com", 443)),
        ProviderId.XAI to listOf(OriginSpec("https", "api.x.ai", 443)),
        ProviderId.FISH_AUDIO to listOf(OriginSpec("https", "api.fish.audio", 443)),
        ProviderId.ELEVENLABS to listOf(OriginSpec("https", "api.elevenlabs.io", 443))
    )

    fun authorize(
        provider: ProviderId,
        category: DataCategory,
        rawUrl: String,
        consentChecker: ProviderConsentChecker
    ): HttpUrl {
        val url = rawUrl.toHttpUrlOrNull()
            ?: throw OriginAuthorizationException("無效的 API 端點網址: $rawUrl")

        if (!consentChecker.isAuthorized(provider, category)) {
            throw OriginAuthorizationException(
                "未授權將 ${category.name} 資料傳送至 ${provider.name}，請先於設定中授權"
            )
        }

        if (provider == ProviderId.CUSTOM_OPENAI_COMPAT) {
            val expected = customOriginProvider()
                ?: throw OriginAuthorizationException("尚未設定自訂端點 Origin")
            val isHttps = url.scheme.equals("https", ignoreCase = true)
            if (!isHttps && !allowCustomCleartextProvider()) {
                throw OriginAuthorizationException("自訂端點未啟用明文 HTTP 開發測試許可")
            }
            if (!expected.matches(url)) {
                throw OriginAuthorizationException(
                    "目標 Origin (${url.scheme}://${url.host}:${url.port}) 與已授權自訂端點不符"
                )
            }
            return url
        }

        val allowed = testOriginOverrides[provider] ?: pinnedOrigins[provider].orEmpty()
        if (allowed.none { it.matches(url) }) {
            throw OriginAuthorizationException(
                "目標 Origin (${url.scheme}://${url.host}:${url.port}) 不在 ${provider.name} 核准清單內"
            )
        }
        return url
    }
}

object SensitiveHeaderRedactor {
    val REDACTED_HEADERS = setOf(
        "authorization",
        "x-goog-api-key",
        "x-api-key",
        "xi-api-key"
    )

    fun redact(headers: Map<String, List<String>>): Map<String, List<String>> =
        headers.mapValues { (name, values) ->
            if (name.lowercase() in REDACTED_HEADERS) listOf("REDACTED") else values
        }
}

class NoRedirectInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val response = chain.proceed(chain.request())
        if (response.code in 300..399) {
            val location = response.header("Location")
            response.close()
            throw RedirectBlockedException(response.code, location)
        }
        return response
    }
}

object SecureHttpClientFactory {
    fun buildClient(
        callTimeoutSec: Long = 25L,
        readTimeoutSec: Long = 25L
    ): OkHttpClient {
        return OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            .callTimeout(callTimeoutSec, TimeUnit.SECONDS)
            .addNetworkInterceptor(NoRedirectInterceptor())
            .build()
    }
}
