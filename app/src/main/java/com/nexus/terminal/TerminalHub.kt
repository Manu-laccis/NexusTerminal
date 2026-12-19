package com.nexus.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.InputMethodManager
import com.termux.terminal.KeyHandler
import com.termux.terminal.TerminalSession
import com.termux.terminal.TerminalSessionClient
import com.termux.view.TerminalView
import com.termux.view.TerminalViewClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicInteger

/** Una finestra del terminale: la sua shell e il momento in cui è partita. */
class TermTab(val id: Int, val session: TerminalSession, val startedAt: Long, val linux: Boolean = false)

/**
 * Tiene vive le shell del terminale finché l'app è aperta (anche se si cambia scheda),
 * il ponte con l'app e lo stato dei tasti CTRL e ALT della barra.
 * Va usato dal thread principale, tranne [ai] e [editHandler] che si leggono da altri thread.
 */
object TerminalHub {
    private const val TAG = "NexusTerminal"
    private const val MIN_FONT = 8
    private const val MAX_FONT = 30
    private const val DEFAULT_FONT = 13
    private const val QUICK_EXIT_MS = 2_000L

    private var appContext: Context? = null
    private var bridge: TerminalBridge? = null
    private val nextId = AtomicInteger(0)

    private val _tabs = MutableStateFlow<List<TermTab>>(emptyList())
    val tabs: StateFlow<List<TermTab>> = _tabs.asStateFlow()

    private val _activeId = MutableStateFlow(-1)
    val activeId: StateFlow<Int> = _activeId.asStateFlow()

    /** Cambia quando una shell finisce: serve a ridisegnare la schermata. */
    private val _revision = MutableStateFlow(0)
    val revision: StateFlow<Int> = _revision.asStateFlow()

    /** CTRL e ALT della barra valgono per il tasto successivo, poi si spengono. */
    val ctrl = MutableStateFlow(false)
    val alt = MutableStateFlow(false)

    val fontSp = MutableStateFlow(DEFAULT_FONT)

    /** L'assistente, per il comando ai. */
    @Volatile
    var ai: AiViewModel? = null

    /** Cosa fare quando la shell chiede di aprire un file nell'editor (comando edit). */
    @Volatile
    var editHandler: ((String) -> Unit)? = null

    /** La vista che mostra il terminale in questo momento, se la scheda è aperta. */
    var view: TerminalView? = null
        private set

    /** Avvia il ponte e la prima finestra, una volta sola. */
    fun ensure(context: Context) {
        val app = context.applicationContext
        if (appContext == null) {
            appContext = app
            val saved = app.getSharedPreferences("nexus_settings", Context.MODE_PRIVATE)
                .getInt("terminal_font_sp", DEFAULT_FONT)
            fontSp.value = saved.coerceIn(MIN_FONT, MAX_FONT)
        }
        if (bridge == null) {
            try {
                TerminalEnv.installRc(app)
                bridge = TerminalBridge(app).also { it.start() }
            } catch (t: Throwable) {
                Log.e(TAG, "ponte non avviato", t)
            }
            PyBridge.warmUp(app)
        }
        if (_tabs.value.isEmpty()) newTab()
        // Le shell restano vive anche con l'app in background.
        TerminalService.start(app)
    }

    /** Chiude tutte le finestre (tasto CHIUDI della notifica). Una nuova si apre riaprendo la scheda. */
    fun shutdown() {
        for (tab in _tabs.value.toList()) {
            remove(tab)
            tab.session.finishIfRunning()
        }
    }

    /** Una finestra che parte già dentro Alpine Linux. Se Alpine non c'è, apre una shell che lo installa. */
    fun newLinuxTab() {
        val app = appContext ?: return
        val proot = TerminalEnv.prootFile(app)
        if (!TerminalEnv.alpineReady(app) || !proot.exists()) {
            newTab(autorun = "alpine install")
            return
        }
        try {
            TerminalEnv.writeAlpineProfile(app)
        } catch (t: Throwable) {
            Log.e(TAG, "profilo di Alpine non scritto", t)
        }
        val sid = nextId.incrementAndGet()
        val session = TerminalSession(
            proot.path,
            TerminalEnv.home(app).path,
            TerminalEnv.linuxArgs(app, java.io.File("/storage/emulated/0").canRead()),
            TerminalEnv.linuxEnvironment(app),
            2000,
            sessionClient
        )
        session.mSessionName = "linux$sid"
        _tabs.update { it + TermTab(sid, session, SystemClock.elapsedRealtime(), linux = true) }
        _activeId.value = sid
    }

    fun newTab(autorun: String? = null) {
        val app = appContext ?: return
        val sid = nextId.incrementAndGet()
        try {
            bridge?.prepareSession(sid)
        } catch (t: Throwable) {
            Log.e(TAG, "canali della finestra $sid non creati", t)
        }
        val session = TerminalSession(
            TerminalEnv.SHELL,
            CodeStore.codeDir(app).path,
            arrayOf("sh"),
            TerminalEnv.environment(app, sid, autorun),
            2000,
            sessionClient
        )
        session.mSessionName = sid.toString()
        _tabs.update { it + TermTab(sid, session, SystemClock.elapsedRealtime()) }
        _activeId.value = sid
    }

    /** Accesso ai file appena concesso: una shell nuova li vede di sicuro. Le altre restano aperte. */
    fun onFilesUnlocked() {
        if (appContext != null) newTab()
    }

    fun select(id: Int) {
        if (_tabs.value.any { it.id == id }) _activeId.value = id
    }

    fun close(id: Int) {
        val tab = _tabs.value.firstOrNull { it.id == id } ?: return
        remove(tab)
        tab.session.finishIfRunning()
        if (_tabs.value.isEmpty()) newTab()
    }

    private fun remove(tab: TermTab) {
        val rest = _tabs.value.filter { it.id != tab.id }
        _tabs.value = rest
        if (_activeId.value == tab.id) _activeId.value = rest.lastOrNull()?.id ?: -1
        try {
            bridge?.releaseSession(tab.id)
        } catch (_: Throwable) {
        }
        _revision.update { it + 1 }
    }

    // ------------------------------------------------------------ vista e tasti

    fun attach(v: TerminalView) {
        view = v
        applyFont()
    }

    fun detach(v: TerminalView) {
        if (view === v) view = null
    }

    fun currentSession(): TerminalSession? =
        view?.currentSession ?: _tabs.value.firstOrNull { it.id == _activeId.value }?.session

    fun zoom(delta: Int) {
        val next = (fontSp.value + delta).coerceIn(MIN_FONT, MAX_FONT)
        if (next == fontSp.value) return
        fontSp.value = next
        appContext?.getSharedPreferences("nexus_settings", Context.MODE_PRIVATE)
            ?.edit()?.putInt("terminal_font_sp", next)?.apply()
        applyFont()
    }

    private fun applyFont() {
        val v = view ?: return
        val density = v.resources.displayMetrics.density
        v.setTextSize((fontSp.value * density).toInt())
    }

    fun showKeyboard() {
        val v = view ?: return
        v.requestFocus()
        val imm = v.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(v, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun takeCtrl(): Boolean = ctrl.value.also { if (it) ctrl.value = false }

    private fun takeAlt(): Boolean = alt.value.also { if (it) alt.value = false }

    /** Un tasto speciale (frecce, Home, Fine...) con CTRL/ALT se erano accesi. */
    fun sendKey(keyCode: Int) {
        val v = view ?: return
        var mod = 0
        if (takeCtrl()) mod = mod or KeyHandler.KEYMOD_CTRL
        if (takeAlt()) mod = mod or KeyHandler.KEYMOD_ALT
        v.handleKeyCode(keyCode, mod)
    }

    /** Caratteri della barra (/ ~ - ...): come se fossero scritti con la tastiera. */
    fun sendChars(text: String) {
        val v = view ?: return
        for (ch in text) v.inputCodePoint(ch.code, false, false)
    }

    /** Byte di controllo mandati così come sono (ESC, TAB, CTRL+C, CTRL+D). */
    fun sendRaw(text: String) {
        currentSession()?.write(text)
    }

    fun paste() {
        currentSession()?.onPasteTextFromClipboard()
    }

    // ------------------------------------------------------------ eventi della sessione

    private val sessionClient = object : TerminalSessionClient {
        override fun onTextChanged(changedSession: TerminalSession) {
            val v = view
            if (v != null && v.currentSession === changedSession) v.onScreenUpdated()
        }

        override fun onTitleChanged(changedSession: TerminalSession) {}

        override fun onSessionFinished(finishedSession: TerminalSession) {
            val tab = _tabs.value.firstOrNull { it.session === finishedSession } ?: return
            if (SystemClock.elapsedRealtime() - tab.startedAt < QUICK_EXIT_MS) {
                // La shell si è chiusa subito: si lascia la finestra com'è, con il suo messaggio, senza rilanciarla.
                _revision.update { it + 1 }
                return
            }
            remove(tab)
            if (_tabs.value.isEmpty()) newTab()
        }

        override fun onCopyTextToClipboard(session: TerminalSession, text: String) {
            val ctx = appContext ?: return
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
            cm.setPrimaryClip(ClipData.newPlainText("terminale", text))
        }

        override fun onPasteTextFromClipboard(session: TerminalSession) {
            val ctx = appContext ?: return
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
            val clip = cm.primaryClip ?: return
            if (clip.itemCount == 0) return
            val text = clip.getItemAt(0).coerceToText(ctx).toString()
            if (text.isNotEmpty()) session.getEmulator()?.paste(text)
        }

        override fun onBell(session: TerminalSession) {}

        override fun onColorsChanged(session: TerminalSession) {
            view?.invalidate()
        }

        override fun onTerminalCursorStateChange(state: Boolean) {}

        override fun getTerminalCursorStyle(): Int? = null

        override fun logError(tag: String?, message: String?) {
            Log.e(tag ?: TAG, message ?: "")
        }

        override fun logWarn(tag: String?, message: String?) {
            Log.w(tag ?: TAG, message ?: "")
        }

        override fun logInfo(tag: String?, message: String?) {}

        override fun logDebug(tag: String?, message: String?) {}

        override fun logVerbose(tag: String?, message: String?) {}

        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {
            Log.e(tag ?: TAG, message ?: "", e)
        }

        override fun logStackTrace(tag: String?, e: Exception?) {
            Log.e(tag ?: TAG, "errore", e)
        }
    }

    // ------------------------------------------------------------ eventi della vista

    val viewClient = object : TerminalViewClient {
        override fun onScale(scale: Float): Float {
            if (scale < 0.9f || scale > 1.1f) {
                zoom(if (scale > 1f) 1 else -1)
                return 1.0f
            }
            return scale
        }

        override fun onSingleTapUp(e: MotionEvent?) {
            showKeyboard()
        }

        override fun shouldBackButtonBeMappedToEscape(): Boolean = false

        override fun shouldEnforceCharBasedInput(): Boolean = true

        override fun shouldUseCtrlSpaceWorkaround(): Boolean = false

        override fun isTerminalViewSelected(): Boolean = true

        override fun copyModeChanged(copyMode: Boolean) {}

        override fun onKeyDown(keyCode: Int, e: KeyEvent?, session: TerminalSession?): Boolean = false

        override fun onKeyUp(keyCode: Int, e: KeyEvent?): Boolean = false

        override fun onLongPress(event: MotionEvent?): Boolean = false

        override fun readControlKey(): Boolean = takeCtrl()

        override fun readAltKey(): Boolean = takeAlt()

        override fun readShiftKey(): Boolean = false

        override fun readFnKey(): Boolean = false

        override fun onCodePoint(codePoint: Int, ctrlDown: Boolean, session: TerminalSession?): Boolean = false

        override fun onEmulatorSet() {}

        override fun logError(tag: String?, message: String?) {
            Log.e(tag ?: TAG, message ?: "")
        }

        override fun logWarn(tag: String?, message: String?) {
            Log.w(tag ?: TAG, message ?: "")
        }

        override fun logInfo(tag: String?, message: String?) {}

        override fun logDebug(tag: String?, message: String?) {}

        override fun logVerbose(tag: String?, message: String?) {}

        override fun logStackTraceWithMessage(tag: String?, message: String?, e: Exception?) {
            Log.e(tag ?: TAG, message ?: "", e)
        }

        override fun logStackTrace(tag: String?, e: Exception?) {
            Log.e(tag ?: TAG, "errore", e)
        }
    }
}
