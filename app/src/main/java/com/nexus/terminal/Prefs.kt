package com.nexus.terminal

import android.content.Context

/** Preferenze salvate sul telefono. */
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

    // ---------------------------------------------------------------- assistente AI

    private const val AI_MODE = "ai_mode"
    private const val CLOUD_URL = "cloud_url"
    private const val CLOUD_KEY = "cloud_key"
    private const val CLOUD_MODEL = "cloud_model"

    /** Modalità dell'assistente: sul telefono (offline) o tramite un servizio online. */
    fun aiMode(context: Context): AiMode =
        if (sp(context).getString(AI_MODE, "LOCAL") == "ONLINE") AiMode.ONLINE else AiMode.LOCAL

    fun setAiMode(context: Context, mode: AiMode) {
        sp(context).edit().putString(AI_MODE, mode.name).apply()
    }

    fun cloudUrl(context: Context): String = sp(context).getString(CLOUD_URL, "") ?: ""
    fun cloudKey(context: Context): String = sp(context).getString(CLOUD_KEY, "") ?: ""
    fun cloudModel(context: Context): String = sp(context).getString(CLOUD_MODEL, "") ?: ""

    fun saveCloud(context: Context, url: String, key: String, model: String) {
        sp(context).edit()
            .putString(CLOUD_URL, url.trim())
            .putString(CLOUD_KEY, key.trim())
            .putString(CLOUD_MODEL, model.trim())
            .apply()
    }

    /** Le impostazioni del servizio online, oppure null se manca qualcosa. */
    fun cloudConfig(context: Context): CloudConfig? {
        val config = CloudConfig(cloudUrl(context), cloudKey(context), cloudModel(context))
        return if (config.isComplete()) config else null
    }
}

enum class AiMode { LOCAL, ONLINE }
