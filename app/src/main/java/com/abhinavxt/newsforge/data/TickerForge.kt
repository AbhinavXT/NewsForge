package com.abhinavxt.newsforge.data

import android.content.Context
import android.net.Uri
import com.chaquo.python.PyException
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.util.UUID

/**
 * TickerForge running inside this app: its Python server, its data and the reader's Kite keys.
 *
 * The code is in `src/main/python`. It serves only this phone, and only this app: every
 * request has to carry [key], which is made afresh each time the app starts.
 */
class TickerForge(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("tickerforge", Context.MODE_PRIVATE)
    private val home = File(app.filesDir, "tickerforge")
    private val lock = Mutex()
    val key: String = UUID.randomUUID().toString()

    private val keysState = MutableStateFlow(hasKeys())
    val configured: StateFlow<Boolean> = keysState.asStateFlow()
    val apiKey: String get() = prefs.getString(API_KEY, "").orEmpty()

    private fun hasKeys() = apiKey.isNotBlank() && !prefs.getString(API_SECRET, null).isNullOrBlank()

    fun setKeys(apiKey: String, secret: String) {
        prefs.edit().putString(API_KEY, apiKey.trim()).putString(API_SECRET, secret.trim()).apply()
        keysState.value = hasKeys()
    }

    /** Kite signs everyone out each morning, so a login counts for its own date only. */
    val loggedInToday: Boolean
        get() = runCatching {
            JSONObject(File(home, "data/kite_token.json").readText()).getString("login_date") == LocalDate.now().toString()
        }.getOrDefault(false)

    /** Starts the server if it is not running. Returns what went wrong, or null. */
    suspend fun start(): String? = call {
        it.callAttr("start", home.path, key, apiKey, prefs.getString(API_SECRET, "").orEmpty(), PORT)
    }

    /** Replaces the phone's TickerForge data with a tickerforge.db copied from the Mac. */
    suspend fun importDatabase(uri: Uri): String? {
        start()?.let { return it }
        val copy = File(app.cacheDir, "tickerforge-import.db")
        return try {
            call {
                app.contentResolver.openInputStream(uri)?.use { from -> copy.outputStream().use(from::copyTo) }
                it.callAttr("import_db", copy.path)
            }
        } finally {
            copy.delete()
        }
    }

    private suspend fun call(block: (com.chaquo.python.PyObject) -> Unit): String? = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                if (!Python.isStarted()) Python.start(AndroidPlatform(app))
                block(Python.getInstance().getModule("nf_server"))
                null
            } catch (e: PyException) {
                // "RuntimeError: Port 5000 is taken": the reader needs only the second half.
                e.message?.substringAfter(": ") ?: "TickerForge could not start"
            } catch (e: java.io.IOException) {
                "Could not read that file"
            }
        }
    }

    companion object {
        /** Kite sends the login back to this port, so it is part of the reader's Kite app settings. */
        const val PORT = 5000
        const val URL = "http://127.0.0.1:$PORT"
        const val COOKIE = "nf_key"
        private const val API_KEY = "api_key"
        private const val API_SECRET = "api_secret"
    }
}
