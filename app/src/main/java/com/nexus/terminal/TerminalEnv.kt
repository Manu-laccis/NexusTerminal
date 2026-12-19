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
    fun environment(context: Context, sid: Int, autorun: String? = null): Array<String> {
        val home = home(context)
        val ipc = ipcDir(context)
        val extra = linkedMapOf<String, String>(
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
        if (autorun != null) extra["NEXUS_AUTORUN"] = autorun
        return merge(System.getenv(), extra)
    }

    // ------------------------------------------------------------ Linux (Alpine con proot)

    fun alpineDir(context: Context) = File(home(context), "alpine")

    fun alpineReady(context: Context) = File(alpineDir(context), "bin/busybox").exists()

    fun prootFile(context: Context) = File(context.applicationInfo.nativeLibraryDir, "libproot.so")

    /** Gli argomenti di proot per aprire direttamente una shell di Alpine (argv[0] è "proot"). */
    fun linuxArgs(context: Context, sdcard: Boolean): Array<String> {
        val a = mutableListOf(
            "proot", "--link2symlink", "--kill-on-exit", "-0", "-r", alpineDir(context).path,
            "-b", "/dev", "-b", "/proc", "-b", "/sys",
            "-b", "${CodeStore.codeDir(context).path}:/root/code"
        )
        if (sdcard) a += listOf("-b", "/storage/emulated/0:/sdcard")
        a += listOf(
            "-w", "/root", "/usr/bin/env", "-i", "HOME=/root", "TERM=xterm-256color", "COLORTERM=truecolor",
            "LANG=C.UTF-8", "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin", "/bin/sh", "-l"
        )
        return a.toTypedArray()
    }

    fun linuxEnvironment(context: Context): Array<String> = merge(
        System.getenv(),
        mapOf(
            "HOME" to home(context).path,
            "TMPDIR" to context.cacheDir.path,
            "PROOT_LOADER" to File(context.applicationInfo.nativeLibraryDir, "libproot-loader.so").path,
            "PROOT_TMP_DIR" to context.cacheDir.path,
            "PROOT_NO_SECCOMP" to "1"
        )
    )

    /** Prompt e alias dentro Alpine (letto dal login della shell di Alpine). */
    fun writeAlpineProfile(context: Context) {
        val dir = File(alpineDir(context), "etc/profile.d")
        dir.mkdirs()
        File(dir, "nexus.sh").writeText(
            "export PS1='nexus:\\w\\$ '\n" +
                "export EDITOR=vi\n" +
                "alias ll='ls -la'\n" +
                "[ -z \"\$NX_MOTD\" ] && NX_MOTD=1 && echo 'Alpine Linux in Nexus Terminal - apk add git bash vim openssh python3 nodejs ...  |  /root/code = i tuoi file, /sdcard = telefono'\n"
        )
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
