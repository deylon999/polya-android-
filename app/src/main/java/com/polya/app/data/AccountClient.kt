package com.polya.app.data

import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

class AccountClient {
    private suspend fun call(
        endpoint: String,
        path: String,
        body: JSONObject,
        token: String = "",
    ): JSONObject =
        withContext(Dispatchers.IO) {
            val url = validateEndpoint(endpoint) ?: error("Укажи HTTPS-адрес сервера.")
            val c = URL(url.trimEnd('/') + path).openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false
                c.requestMethod = "POST"
                c.connectTimeout = 10000
                c.readTimeout = 15000
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                if (token.isNotBlank()) c.setRequestProperty("Authorization", "Bearer $token")
                c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                when (val code = c.responseCode) {
                    200 -> JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                    400 -> error("Проверь email и пароль (не менее 10 символов).")
                    401 -> error("Неверный email или пароль.")
                    409 -> error("Этот email уже зарегистрирован.")
                    429 -> error("Слишком много попыток. Попробуй позже.")
                    else -> error("Сервер недоступен ($code).")
                }
            } finally {
                c.disconnect()
            }
        }

    suspend fun signIn(
        endpoint: String,
        email: String,
        password: String,
        register: Boolean,
    ): DictionarySettings {
        val url = validateEndpoint(endpoint) ?: error("Укажи HTTPS-адрес сервера.")
        val j =
            call(
                url,
                if (register) "/v1/auth/register" else "/v1/auth/login",
                JSONObject().put("email", email.trim()).put("password", password),
            )
        return DictionarySettings(
            url,
            j.getString("token"),
            j.getString("user_id"),
            j.getString("email"),
        )
    }

    suspend fun logout(s: DictionarySettings) {
        call(s.endpoint, "/v1/auth/logout", JSONObject(), s.token)
    }
}
