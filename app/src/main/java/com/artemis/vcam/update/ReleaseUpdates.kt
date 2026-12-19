package com.artemis.vcam.update

import android.content.Context
import com.artemis.vcam.BuildConfig
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal class ReleaseUpdates(context: Context, private val scope: CoroutineScope) {
    sealed interface Result {
        data object Idle : Result
        data object Checking : Result
        data object Current : Result
        data object Error : Result
        data class Available(val tag: String) : Result {
            val url get() = "$RELEASES/tag/$tag"
        }
    }

    private val preferences = context.getSharedPreferences("openvcam_updates", Context.MODE_PRIVATE)
    private val _automatic = MutableStateFlow(preferences.getBoolean("check_at_startup", true))
    val automatic = _automatic.asStateFlow()
    private val _result = MutableStateFlow<Result>(Result.Idle)
    val result = _result.asStateFlow()
    private val _prompt = MutableStateFlow<Result.Available?>(null)
    val prompt = _prompt.asStateFlow()

    fun setAutomatic(enabled: Boolean) {
        preferences.edit().putBoolean("check_at_startup", enabled).apply()
        _automatic.value = enabled
        if (!enabled) dismiss()
    }

    fun dismiss() { _prompt.value = null }

    fun check(manual: Boolean) {
        if ((!manual && !_automatic.value) || _result.value == Result.Checking) return
        _result.value = Result.Checking
        scope.launch {
            val found = try {
                withContext(Dispatchers.IO) { request() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Result.Error
            }
            _result.value = found
            if (!manual && _automatic.value && found is Result.Available) _prompt.value = found
        }
    }

    private fun request(): Result {
        // Artemis fork: never contact upstream's GitHub repo for update checks.
        return Result.Current

        @Suppress("UNREACHABLE_CODE")
        val connection = URL(API).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "OpenVCam/${BuildConfig.VERSION_NAME}")
            if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("GitHub release unavailable")
            val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val buffer = CharArray(4096)
                buildString {
                    while (true) {
                        val count = reader.read(buffer)
                        if (count < 0) break
                        if (length + count > 256 * 1024) throw IOException("GitHub response too large")
                        append(buffer, 0, count)
                    }
                }
            }
            val release = JSONObject(body)
            if (release.optBoolean("draft") || release.optBoolean("prerelease")) return Result.Error
            val tag = release.getString("tag_name")
            return when (ReleaseVersion.isNewer(tag, BuildConfig.VERSION_NAME)) {
                true -> Result.Available(tag)
                false -> Result.Current
                null -> Result.Error
            }
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val API = "https://api.github.com/repos/Berkwe/Open-Vcam/releases/latest"
        private const val RELEASES = "https://github.com/Berkwe/Open-Vcam/releases"
    }
}
