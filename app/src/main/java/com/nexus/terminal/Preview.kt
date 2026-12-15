package com.nexus.terminal

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView

private const val MAX_LOG_LINES = 200

private val HEAD_TAG = Regex("<head(?:\\s[^>]*)?>", RegexOption.IGNORE_CASE)
private val HTML_TAG = Regex("<html(?:\\s[^>]*)?>", RegexOption.IGNORE_CASE)

// Lo script sta su una sola riga: così i numeri di riga degli errori restano quelli del file.
private const val CONSOLE_JS =
    "(function(){" +
        "function f(a){try{if(a===undefined)return 'undefined';if(a===null)return 'null';" +
        "if(typeof a==='string')return a;if(a instanceof Error)return a.stack||String(a);" +
        "if(typeof a==='object')return JSON.stringify(a);return String(a);}catch(e){return String(a);}}" +
        "['log','info','debug','warn','error'].forEach(function(k){var o=console[k];" +
        "console[k]=function(){var p=[];for(var i=0;i<arguments.length;i++)p.push(f(arguments[i]));" +
        "try{NexusConsole.log(k,p.join(' '));}catch(e){}" +
        "if(o)o.apply(console,arguments);};});" +
        "window.addEventListener('error',function(e){try{NexusConsole.log('error'," +
        "String(e.message)+(e.lineno?' (riga '+e.lineno+')':''));}catch(x){}});" +
        "window.addEventListener('unhandledrejection',function(e){try{NexusConsole.log('error'," +
        "'Promise rifiutata: '+f(e.reason));}catch(x){}});" +
        "})();"

/** Aggiunge alla pagina lo script che inoltra console.log ed errori all'app. */
fun injectConsole(html: String): String {
    val tag = "<script>$CONSOLE_JS</script>"
    val head = HEAD_TAG.find(html)
    if (head != null) {
        val at = head.range.last + 1
        return html.substring(0, at) + tag + html.substring(at)
    }
    val root = HTML_TAG.find(html)
    if (root != null) {
        val at = root.range.last + 1
        return html.substring(0, at) + tag + html.substring(at)
    }
    return "<!doctype html><meta charset=\"utf-8\">" + tag + html
}

/**
 * Anteprima di una pagina HTML. Il log della console finisce in [lines].
 * Con [blockNet] attivo la pagina non può caricare nulla da internet.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PreviewView(
    html: String,
    blockNet: Boolean,
    lines: SnapshotStateList<String>,
    modifier: Modifier = Modifier
) {
    AndroidView(
        factory = { ctx ->
            val main = Handler(Looper.getMainLooper())
            WebView(ctx).apply {
                settings.javaScriptEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.blockNetworkLoads = blockNet
                setBackgroundColor(android.graphics.Color.WHITE)
                addJavascriptInterface(object {
                    @JavascriptInterface
                    fun log(level: String, message: String) {
                        val prefix = when (level) {
                            "warn" -> "⚠ "
                            "error" -> "✖ "
                            else -> ""
                        }
                        main.post {
                            lines.add(prefix + message)
                            while (lines.size > MAX_LOG_LINES) lines.removeAt(0)
                        }
                    }
                }, "NexusConsole")
            }
        },
        update = { web ->
            // Ricarica solo se l'HTML è cambiato, non a ogni ricomposizione.
            if (web.tag != html) {
                web.tag = html
                web.settings.blockNetworkLoads = blockNet
                web.loadDataWithBaseURL(
                    "https://nexus.local/",
                    injectConsole(html),
                    "text/html",
                    "utf-8",
                    null
                )
            }
        },
        modifier = modifier
    )
}
