package com.nexus.terminal

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat

/**
 * Accesso ai file del telefono (Download, Foto, ...) per il terminale: lo "sblocco overdrive".
 *
 * Da Android 11 non esiste una finestrella di richiesta come per le notifiche: l'app può solo
 * aprire la schermata di sistema "Accesso a tutti i file", dove l'utente attiva un interruttore.
 * Prima di Android 11 basta il normale permesso di scrittura.
 */
object FileAccess {

    /** True se la shell può leggere e scrivere in /sdcard. */
    fun isGranted(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }

    /** Android 11 e successivi: serve la schermata di sistema. Prima basta il permesso normale. */
    val needsSystemScreen: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    /** La schermata "Accesso a tutti i file" di questa app (con ripiego sull'elenco generale). */
    fun settingsIntent(context: Context): Intent {
        val pkg = Uri.parse("package:${context.packageName}")
        return if (needsSystemScreen) {
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkg)
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
        }
    }

    /** Se la schermata dell'app non esiste su questo telefono si prova l'elenco di tutte le app. */
    fun fallbackIntent(): Intent =
        if (needsSystemScreen) Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
        else Intent(Settings.ACTION_SETTINGS)

    /** Cartella principale dei file del telefono. */
    const val ROOT = "/sdcard"
}
