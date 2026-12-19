package com.nexus.terminal

import android.content.Context
import java.io.File

/** Cartelle, variabili e file di avvio della shell del terminale. */
object TerminalEnv {
    /** La shell di Android (mksh). */
    const val SHELL = "/system/bin/sh"

    /** La "casa" dell'utente nel terminale: contiene i file di avvio della shell. */
    fun home(context: Context): File = File(context.filesDir, "home").apply { mkdirs() }

    /** Cartella dei canali di comunicazione tra la shell e l'app. */
    fun ipcDir(context: Context): File = File(context.filesDir, "ipc").apply { mkdirs() }

    fun rspFile(ipc: File, sid: Int) = File(ipc, "rsp.$sid")

    fun stFile(ipc: File, sid: Int) = File(ipc, "st.$sid")

    /** Riscrive i file di avvio della shell (a ogni avvio, così si aggiornano con l'app). */
    fun installRc(context: Context) {
        val home = home(context)
        val rc = context.assets.open("nexusrc.sh").use { it.readBytes() }
        File(home, ".nexusrc").writeBytes(rc)
        // Se la shell cerca da sola il suo file di avvio, trova questo: legge lo stesso script.
        File(home, ".mkshrc").writeText("[ -r \"\$HOME/.nexusrc\" ] && . \"\$HOME/.nexusrc\"\n")
    }

    /** Le variabili d'ambiente della shell di una finestra del terminale. */
    fun environment(context: Context, sid: Int): Array<String> {
        val home = home(context)
        val ipc = ipcDir(context)
        val extra = linkedMapOf(
            "TERM" to "xterm-256color",
            "COLORTERM" to "truecolor",
            "LANG" to "en_US.UTF-8",
            "SHELL" to SHELL,
            "HOME" to home.path,
            "TMPDIR" to context.cacheDir.path,
            "ENV" to File(home, ".nexusrc").path,
            "HISTFILE" to File(home, ".nexus_history").path,
            "NEXUS_IPC" to ipc.path,
            "NEXUS_RSP" to rspFile(ipc, sid).path,
            "NEXUS_ST" to stFile(ipc, sid).path,
            "NEXUS_SID" to sid.toString(),
            "NEXUS_LIB" to context.applicationInfo.nativeLibraryDir,
            "NEXUS_CODE" to CodeStore.codeDir(context).path,
            "NEXUS_FILES" to (if (FileAccess.isGranted(context)) "1" else "0")
        )
        return merge(System.getenv(), extra)
    }

    /**
     * Unisce l'ambiente dell'app con le variabili del terminale. Toglie quelle che farebbero
     * partire la shell con librerie dell'app, e si assicura che in PATH ci siano le cartelle dei comandi di Android.
     */
    fun merge(base: Map<String, String>, extra: Map<String, String>): Array<String> {
        val env = LinkedHashMap<String, String>()
        for ((k, v) in base) {
            if (k == "LD_PRELOAD" || k == "LD_LIBRARY_PATH") continue
            env[k] = v
        }
        env.putAll(extra)
        env["PATH"] = withSystemPaths(env["PATH"])
        return env.map { (k, v) -> "$k=$v" }.toTypedArray()
    }

    fun withSystemPaths(path: String?): String {
        val parts = path.orEmpty().split(':').filter { it.isNotEmpty() }
        val head = listOf("/system/bin", "/system/xbin").filter { it !in parts }
        return (head + parts).joinToString(":")
    }
}
