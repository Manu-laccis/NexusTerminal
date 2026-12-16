package com.nexus.terminal

import android.content.Context

/** Preferenze dell'editor salvate sul telefono. */
object Prefs {
    private const val FILE = "nexus_prefs"
    private const val BLOCK_NET = "block_net_preview"
    private const val CONSOLE = "console_preview"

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
}
