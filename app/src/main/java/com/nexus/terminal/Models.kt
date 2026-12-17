package com.nexus.terminal

/**
 * Un modello locale tra cui scegliere. Tutti usano il formato dei messaggi ChatML
 * (<|im_start|> ... <|im_end|>), quindi il motore dell'app li gestisce allo stesso modo.
 */
data class LocalModel(
    val id: String,
    /** Etichetta breve dell'uso: SVAGO, CODICE, SENZA FILTRI. */
    val title: String,
    val name: String,
    val file: String,
    val url: String,
    val sizeLabel: String,
    /** Dimensione approssimata: serve per il controllo dello spazio e per l'avanzamento iniziale. */
    val sizeBytes: Long,
    /** Sotto questa soglia il file è sicuramente incompleto. */
    val minValidBytes: Long,
    /** File di versioni precedenti dell'app: se già presenti si usano, senza riscaricare. */
    val legacyFiles: List<String> = emptyList(),
    val about: String,
    val system: String = Chat.SYSTEM,
    /** Creatività nelle risposte a parole (con il codice si usa sempre un valore basso e preciso). */
    val textTemperature: Double = 0.5,
    /** Penalità sulle parole ripetute nelle risposte a parole: più alta per i modelli che si incantano. */
    val repeatPenalty: Double = 1.1,
    /** Connessioni in parallelo per il download: più alte per i file grandi. */
    val parts: Int = 4
)

object ModelCatalog {
    const val FUN_ID = "fun"
    const val CODER_ID = "coder"
    const val FREE_ID = "free"

    val smol = LocalModel(
        id = FUN_ID,
        title = "SVAGO",
        name = "SmolLM2 360M",
        file = "SmolLM2-360M-Instruct-Q4_K_M.gguf",
        url = "https://huggingface.co/unsloth/SmolLM2-360M-Instruct-GGUF/resolve/main/" +
            "SmolLM2-360M-Instruct-Q4_K_M.gguf",
        sizeLabel = "circa 270 MB",
        sizeBytes = 271_000_000L,
        minValidBytes = 240_000_000L,
        about = "Molto leggero e veloce, per chiacchierare e scherzare. Meno preciso, in italiano è limitato.",
        // Il modello è addestrato soprattutto in inglese: le istruzioni in inglese le segue meglio.
        system = "You are Nexus, a friendly and funny chat buddy. " +
            "Always reply in Italian, in one or two short, natural sentences. " +
            "Answer what the user asks. Never repeat the same word or phrase.",
        textTemperature = 0.6,
        repeatPenalty = 1.25
    )

    val coder = LocalModel(
        id = CODER_ID,
        title = "CODICE",
        name = "Qwen2.5-Coder 0.5B",
        file = "qwen2.5-coder-0.5b-instruct-q4_k_m.gguf",
        url = "https://huggingface.co/Qwen/Qwen2.5-Coder-0.5B-Instruct-GGUF/resolve/main/" +
            "qwen2.5-coder-0.5b-instruct-q4_k_m.gguf",
        sizeLabel = "circa 490 MB",
        sizeBytes = 491_000_000L,
        minValidBytes = 420_000_000L,
        legacyFiles = listOf("qwen2.5-coder-0.5b-instruct-q4_0.gguf"),
        about = "Il modello di sempre: leggero e pensato per il codice.",
        textTemperature = 0.4
    )

    val free = LocalModel(
        id = FREE_ID,
        title = "SENZA FILTRI",
        name = "Qwen2.5 1.5B senza filtri",
        file = "Qwen2.5-1.5B-Instruct-abliterated.Q4_K_S.gguf",
        url = "https://huggingface.co/mradermacher/Qwen2.5-1.5B-Instruct-abliterated-GGUF/resolve/main/" +
            "Qwen2.5-1.5B-Instruct-abliterated.Q4_K_S.gguf",
        sizeLabel = "circa 1 GB",
        sizeBytes = 1_050_000_000L,
        minValidBytes = 800_000_000L,
        about = "Il più potente ma anche il più pesante: sui telefoni vecchi può essere lento. " +
            "Versione modificata da terzi che non rifiuta le richieste: l'uso è a tua responsabilità.",
        textTemperature = 0.5,
        parts = 6
    )

    /** Nell'ordine in cui compaiono: dal più leggero al più pesante. */
    val all: List<LocalModel> = listOf(smol, coder, free)

    val default: LocalModel = coder

    fun byId(id: String?): LocalModel = all.firstOrNull { it.id == id } ?: default
}
