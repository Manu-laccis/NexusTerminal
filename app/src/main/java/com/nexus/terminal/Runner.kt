package com.nexus.terminal

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.JsResult
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Esegue codice Python (Chaquopy) con accesso a internet. Il risultato torna sul thread principale. */
fun runPython(context: Context, code: String, onDone: (RunResult) -> Unit) {
    val appContext = context.applicationContext
    val main = Handler(Looper.getMainLooper())
    Thread {
        val start = System.currentTimeMillis()
        val result = try {
            if (!com.chaquo.python.Python.isStarted()) {
                com.chaquo.python.Python.start(
                    com.chaquo.python.android.AndroidPlatform(appContext)
                )
            }
            val res = com.chaquo.python.Python.getInstance()
                .getModule("runner")
                .callAttr("run", code, 20)
                .asList()
            RunResult(
                res[0].toBoolean(),
                res[1].toString().trimEnd(),
                System.currentTimeMillis() - start
            )
        } catch (e: Throwable) {
            RunResult(false, "Errore del motore Python: ${e.message}", System.currentTimeMillis() - start)
        }
        main.post { onDone(result) }
    }.start()
}

data class RunResult(val ok: Boolean, val output: String, val ms: Long)

private const val MAX_OUTPUT = 30_000
private const val RUN_TIMEOUT_MS = 10_000L

/**
 * Esegue codice JavaScript in un WebView nascosto, senza rete e senza accesso ai file.
 * L'output di console.log, console.warn e console.error viene raccolto e restituito.
 * Va avviato dal thread principale.
 */
class JsRun(
    private val context: Context,
    private val code: String,
    private val onDone: (RunResult) -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val out = StringBuilder()
    private val startTime = System.currentTimeMillis()

    @Volatile
    private var failed = false
    private var finished = false
    private var web: WebView? = null

    private val timeoutTask = Runnable {
        append("✖ Interrotto: superato il tempo massimo (${RUN_TIMEOUT_MS / 1000} s)")
        failed = true
        finish()
    }

    private fun append(line: String) {
        synchronized(out) {
            if (out.length < MAX_OUTPUT) out.append(line).append('\n')
        }
    }

    private inner class Bridge {
        @JavascriptInterface
        fun log(level: String, message: String) {
            val prefix = when (level) {
                "warn" -> "⚠ "
                "error", "fatal" -> "✖ "
                else -> ""
            }
            if (level == "fatal") failed = true
            append(prefix + message)
        }

        @JavascriptInterface
        fun done() {
            main.post { finish() }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun start() {
        val view = WebView(context)
        web = view

        view.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true
        }
        view.addJavascriptInterface(Bridge(), "Nexus")

        view.webChromeClient = object : WebChromeClient() {
            override fun onJsAlert(
                view: WebView?,
                url: String?,
                message: String?,
                result: JsResult?
            ): Boolean {
                append("alert: $message")
                result?.confirm()
                return true
            }

            override fun onJsConfirm(
                view: WebView?,
                url: String?,
                message: String?,
                result: JsResult?
            ): Boolean {
                append("confirm: $message")
                result?.cancel()
                return true
            }
        }

        view.webViewClient = object : WebViewClient() {
            override fun onRenderProcessGone(
                view: WebView?,
                detail: RenderProcessGoneDetail?
            ): Boolean {
                append("✖ Il motore JavaScript si è fermato")
                failed = true
                finish()
                return true
            }
        }

        view.loadDataWithBaseURL(
            "https://nexus.local/",
            buildPage(),
            "text/html",
            "utf-8",
            null
        )
        main.postDelayed(timeoutTask, RUN_TIMEOUT_MS)
    }

    private fun finish() {
        if (finished) return
        finished = true
        main.removeCallbacks(timeoutTask)
        web?.apply {
            stopLoading()
            destroy()
        }
        web = null
        val text = synchronized(out) { out.toString().trimEnd() }
        onDone(RunResult(!failed, text, System.currentTimeMillis() - startTime))
    }

    private fun buildPage(): String {
        val prefix = HEADER + "<script>\n"
        val offset = prefix.count { it == '\n' }
        val safeCode = code.replace(Regex("</script", RegexOption.IGNORE_CASE)) { "<\\/script" }
        return prefix.replace("__LINEOFF__", offset.toString()) +
            safeCode +
            "\n</script></body></html>"
    }

    private companion object {
        // Nota: niente simbolo dollaro qui dentro, è una stringa Kotlin.
        val HEADER = """<!doctype html>
<html><head><meta charset="utf-8"><script>
var __off = __LINEOFF__;
(function () {
  function fmt(a) {
    try {
      if (a === undefined) return 'undefined';
      if (a === null) return 'null';
      if (typeof a === 'string') return a;
      if (a instanceof Error) return a.stack || (a.name + ': ' + a.message);
      if (typeof a === 'function') return String(a);
      if (typeof a === 'object') return JSON.stringify(a);
      return String(a);
    } catch (e) { return String(a); }
  }
  function send(level) {
    return function () {
      var parts = [];
      for (var i = 0; i < arguments.length; i++) parts.push(fmt(arguments[i]));
      Nexus.log(level, parts.join(' '));
    };
  }
  console.log = send('log'); console.info = send('log'); console.debug = send('log');
  console.warn = send('warn'); console.error = send('error');
  window.onerror = function (msg, src, line) {
    var l = line - __off;
    Nexus.log('fatal', String(msg) + (l > 0 ? ' (riga ' + l + ')' : ''));
    return true;
  };
  window.addEventListener('unhandledrejection', function (e) {
    Nexus.log('fatal', 'Promise rifiutata: ' + fmt(e.reason));
  });
  var tmo = {}, itv = {}, nt = 0, ni = 0;
  var st = window.setTimeout, si = window.setInterval;
  var ct = window.clearTimeout, ci = window.clearInterval;
  window.setTimeout = function (f, t) {
    var a = Array.prototype.slice.call(arguments, 2);
    var id = st(function () { delete tmo[id]; nt--; f.apply(window, a); }, t);
    tmo[id] = 1; nt++;
    return id;
  };
  window.clearTimeout = function (id) { if (tmo[id]) { delete tmo[id]; nt--; } ct(id); };
  window.setInterval = function (f, t) {
    var a = Array.prototype.slice.call(arguments, 2);
    var id = si(function () { f.apply(window, a); }, t);
    itv[id] = 1; ni++;
    return id;
  };
  window.clearInterval = function (id) { if (itv[id]) { delete itv[id]; ni--; } ci(id); };
  function check() { if (nt === 0 && ni === 0) { Nexus.done(); } else { st(check, 100); } }
  window.addEventListener('load', function () { st(check, 50); });
})();
</script></head><body>
"""
    }
}

/** Controlla e formatta un testo JSON. */
object JsonTools {
    fun format(text: String): RunResult {
        val start = System.currentTimeMillis()
        return try {
            val tokener = JSONTokener(text)
            val value = tokener.nextValue()
            if (tokener.nextClean() != '\u0000') {
                throw IllegalArgumentException("testo in più dopo il valore JSON")
            }
            val pretty = when (value) {
                is JSONObject -> value.toString(2)
                is JSONArray -> value.toString(2)
                else -> value.toString()
            }
            RunResult(true, "JSON valido\n\n$pretty", System.currentTimeMillis() - start)
        } catch (e: Exception) {
            RunResult(false, "JSON non valido: ${e.message}", System.currentTimeMillis() - start)
        }
    }
}
