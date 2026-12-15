package cz.jonas.bakaplus

import android.app.Application
import android.content.Context
import android.os.Handler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewOutcomeReceiver
import androidx.webkit.WebViewStartUpConfig
import androidx.webkit.WebViewStartUpResult
import androidx.webkit.WebViewStartupException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class BakaPlusApp : Application() {

    override fun onCreate() {
        super.onCreate()
        val ioExecutor = Executors.newSingleThreadExecutor()

        ioExecutor.execute {
            try {
                getSharedPreferences("BakaPlusPrefs", Context.MODE_PRIVATE).getBoolean("isLoggedIn", false)
            } catch (_: Exception) {}
        }

        try {
            val config = WebViewStartUpConfig.Builder(ioExecutor)
                .setShouldRunUiThreadStartUpTasks(true)
                .build()

            WebViewCompat.startUpWebView(
                applicationContext,
                config,
                object : WebViewOutcomeReceiver<WebViewStartUpResult, WebViewStartupException> {
                    override fun onResult(result: WebViewStartUpResult) {
                        markReady()
                    }

                    override fun onError(error: WebViewStartupException) {
                        markReady()
                    }
                }
            )
        } catch (_: Throwable) {
            markReady()
        }
    }

    companion object {
        private val webViewReady = AtomicBoolean(false)
        private val pendingCallbacks = CopyOnWriteArrayList<Pair<Handler, () -> Unit>>()

        private fun markReady() {
            if (webViewReady.compareAndSet(false, true)) {
                val toRun = ArrayList(pendingCallbacks)
                pendingCallbacks.clear()
                for ((handler, action) in toRun) {
                    handler.post(action)
                }
            }
        }

        fun runWhenWebViewReady(handler: Handler, action: () -> Unit) {
            if (webViewReady.get()) {
                action()
                return
            }
            val entry = handler to action
            pendingCallbacks.add(entry)
            if (webViewReady.get()) {
                if (pendingCallbacks.remove(entry)) {
                    handler.post(action)
                }
                return
            }
            handler.postDelayed({
                if (pendingCallbacks.remove(entry)) {
                    markReady()
                    action()
                }
            }, 1500L)
        }
    }
}
