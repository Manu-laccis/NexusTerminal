package com.nexus.terminal

import android.content.Context

/** Preferenze dell'editor salvate sul telefono. */
object Prefs {
    private const val FILE = "nexus_prefs"
    private const val BLOCK_NET = "block_net_preview"
    private const val CONSOLE = "console_preview"
    private const val ACCENT = "accent_color"
    private const val ANIMATIONS = "animations"
    private const val SNAKE_BEST = "snake_best"
    private const val FILES_ASKED = "files_asked"

    private fun sp(context: Context) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** Se attivo, l'anteprima HTML non può caricare nulla da internet. */
    fun blockNet(context: Context): Boolean = sp(context).getBoolean(BLOCK_NET, false)

    fun setBlockNet(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(BLOCK_NET, value).apply()
    }

    /** Se attivo, sotto l'anteprima HTML compare la console. */
    fun showConsole(context: Context): Boolean = sp(context).getBoolean(CONSOLE, true)

    fun setShowConsole(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(CONSOLE, value).apply()
    }

    /** Colore principale scelto (posizione nell'elenco di Look). */
    fun accent(context: Context): Int = sp(context).getInt(ACCENT, 0)

    fun setAccent(context: Context, value: Int) {
        sp(context).edit().putInt(ACCENT, value).apply()
    }

    /** Animazioni (avvio, pioggia di codice, cursore): attive di base. */
    fun animations(context: Context): Boolean = sp(context).getBoolean(ANIMATIONS, true)

    fun setAnimations(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(ANIMATIONS, value).apply()
    }

    /** Record del mini game Snake. */
    fun snakeBest(context: Context): Int = sp(context).getInt(SNAKE_BEST, 0)

    fun setSnakeBest(context: Context, value: Int) {
        sp(context).edit().putInt(SNAKE_BEST, value).apply()
    }

    /** Il terminale ha già proposto lo sblocco dei file (lo fa una volta sola da solo). */
    fun filesAsked(context: Context): Boolean = sp(context).getBoolean(FILES_ASKED, false)

    fun setFilesAsked(context: Context, value: Boolean) {
        sp(context).edit().putBoolean(FILES_ASKED, value).apply()
    }
}
