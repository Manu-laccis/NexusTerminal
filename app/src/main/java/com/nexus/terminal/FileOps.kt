package com.nexus.terminal

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** Operazioni sui file per l'Esplora file. Gli errori sono IOException con un messaggio in italiano. */
object FileOps {

    data class Entry(val file: File, val isDir: Boolean, val size: Long, val modified: Long) {
        val name: String get() = file.name
    }

    /** Cartelle prima, poi file; ordine alfabetico senza badare alle maiuscole. */
    fun list(dir: File): List<Entry> {
        val all = dir.listFiles() ?: return emptyList()
        return all.map { Entry(it, it.isDirectory, if (it.isDirectory) 0L else it.length(), it.lastModified()) }
            .sortedWith(compareBy<Entry>({ !it.isDir }, { it.name.lowercase() }))
    }

    fun sizeLabel(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        bytes < 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
        else -> String.format(java.util.Locale.US, "%.2f GB", bytes / (1024.0 * 1024 * 1024))
    }

    /** Percorso in stile Windows: le radici note diventano C:\... e D:\, il resto resta con le barre rovesciate. */
    fun winPath(file: File, roots: List<Pair<File, String>>): String {
        val path = file.absolutePath
        for ((root, label) in roots) {
            val r = root.absolutePath
            if (path == r) return label
            if (path.startsWith("$r/")) return label.trimEnd('\\') + path.substring(r.length).replace('/', '\\')
        }
        return path.replace('/', '\\')
    }

    /** Un nome libero nella cartella: se esiste già diventa "nome (2).ext", "nome (3).ext"... */
    fun uniqueTarget(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists() && !isLink(f)) return f
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var n = 2
        while (true) {
            f = File(dir, "$base ($n)$ext")
            if (!f.exists() && !isLink(f)) return f
            n++
        }
    }

    private fun isLink(f: File): Boolean = Files.isSymbolicLink(f.toPath())

    /** True se child è lo stesso percorso di parent o sta dentro di lui. */
    fun isInside(parent: File, child: File): Boolean {
        val p = parent.canonicalPath
        val c = child.canonicalPath
        return c == p || c.startsWith(p.trimEnd('/') + "/")
    }

    fun validName(raw: String): String? {
        val n = raw.trim()
        if (n.isEmpty() || n == "." || n == ".." || n.contains('/') || n.contains('\u0000') || n.length > 120) return null
        return n
    }

    fun newFolder(dir: File, raw: String): File {
        val name = validName(raw) ?: throw IOException("Nome non valido")
        val f = File(dir, name)
        if (f.exists()) throw IOException("Esiste già: $name")
        if (!f.mkdirs()) throw IOException("Impossibile creare la cartella")
        return f
    }

    fun newFile(dir: File, raw: String): File {
        val name = validName(raw) ?: throw IOException("Nome non valido")
        val f = File(dir, name)
        if (f.exists()) throw IOException("Esiste già: $name")
        if (!f.createNewFile()) throw IOException("Impossibile creare il file")
        return f
    }

    fun rename(f: File, raw: String): File {
        val name = validName(raw) ?: throw IOException("Nome non valido")
        val target = File(f.parentFile, name)
        if (target.exists()) throw IOException("Esiste già: $name")
        if (!f.renameTo(target)) throw IOException("Impossibile rinominare")
        return target
    }

    /** Copia un file o una cartella dentro destDir (con nome libero). I collegamenti restano collegamenti. */
    fun copy(src: File, destDir: File): File {
        if (!src.exists() && !isLink(src)) throw IOException("L'origine non esiste più")
        if (src.isDirectory && isInside(src, destDir)) throw IOException("Non puoi copiare una cartella dentro se stessa")
        val target = uniqueTarget(destDir, src.name)
        copyInto(src.toPath(), target.toPath())
        return target
    }

    private fun copyInto(src: Path, dst: Path) {
        when {
            Files.isSymbolicLink(src) -> Files.createSymbolicLink(dst, Files.readSymbolicLink(src))
            Files.isDirectory(src, LinkOption.NOFOLLOW_LINKS) -> {
                Files.createDirectory(dst)
                Files.newDirectoryStream(src).use { s -> for (c in s) copyInto(c, dst.resolve(c.fileName.toString())) }
            }
            else -> Files.copy(src, dst)
        }
    }

    /** Sposta dentro destDir: prima prova con la rinomina, altrimenti copia e poi elimina. */
    fun move(src: File, destDir: File): File {
        if (src.isDirectory && isInside(src, destDir)) throw IOException("Non puoi spostare una cartella dentro se stessa")
        if (src.parentFile?.canonicalPath == destDir.canonicalPath) return src
        val target = uniqueTarget(destDir, src.name)
        if (src.renameTo(target)) return target
        val copied = copy(src, destDir)
        if (!delete(src)) throw IOException("Copiato in ${copied.name}, ma l'originale non si può eliminare")
        return copied
    }

    /** Elimina un file o una cartella con tutto il contenuto. Non entra nei collegamenti. */
    fun delete(f: File): Boolean {
        if (isLink(f) || !f.isDirectory) return f.delete()
        f.setWritable(true)
        var ok = true
        for (c in f.listFiles().orEmpty()) ok = delete(c) && ok
        return f.delete() && ok
    }

    /** Un nome adatto alla cartella dei codici (solo lettere, numeri, . _ -; al massimo 40 caratteri). */
    fun codeName(name: String): String {
        var n = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        if (n.isEmpty() || !n[0].isLetterOrDigit() && n[0] != '_' && n[0] != '-') n = "_$n"
        if (n.length > 40) {
            val dot = n.lastIndexOf('.')
            val ext = if (dot > 0 && n.length - dot <= 8) n.substring(dot) else ""
            n = n.substring(0, 40 - ext.length) + ext
        }
        return n
    }

    /** Un file di testo piccolo, che l'editor può aprire. */
    fun looksLikeText(f: File, maxBytes: Long = 1_000_000L): Boolean {
        if (!f.isFile || f.length() > maxBytes) return false
        return try {
            f.inputStream().use { s ->
                val buf = ByteArray(2048)
                val n = s.read(buf)
                (0 until maxOf(n, 0)).none { buf[it] == 0.toByte() }
            }
        } catch (_: IOException) {
            false
        }
    }
}
