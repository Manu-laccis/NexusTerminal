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
    val parts: Int = 4,
    /** Quanta conversazione precedente (in caratteri) rimandare al modello a ogni domanda. */
    val historyChars: Int = ModelSpec.HISTORY_CHARS
)

object ModelCatalog {
    const val FUN_ID = "fun"
    const val CODER_ID = "coder"
    const val FREE_ID = "free"

    val chat = LocalModel(
        id = FUN_ID,
        title = "SVAGO",
        name = "Qwen2.5 0.5B",
        file = "qwen2.5-0.5b-instruct-q4_0.gguf",
        url = "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/" +
            "qwen2.5-0.5b-instruct-q4_0.gguf",
        sizeLabel = "circa 430 MB",
        sizeBytes = 429_000_000L,
        minValidBytes = 380_000_000L,
        about = "Leggero e veloce, per chiacchierare e scherzare. Capisce bene l'italiano, " +
            "ma non è specializzato sul codice.",
        system = "Sei Nexus, un compagno simpatico per chiacchierare. " +
            "Rispondi sempre in italiano, in modo breve e naturale, con una o due frasi. " +
            "Rispondi a quello che ti chiede l'utente e non ripetere le stesse parole.",
        // Un modello così piccolo tende a ricopiare le sue risposte precedenti: si rimanda poca
        // cronologia e si penalizzano di più le ripetizioni.
        textTemperature = 0.8,
        repeatPenalty = 1.2,
        historyChars = 350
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
        sizeLabel = "circa 940 MB",
        sizeBytes = 940_000_000L,
        minValidBytes = 850_000_000L,
        about = "Il più potente ma anche il più pesante: sui telefoni vecchi può essere lento. " +
            "Versione modificata da terzi che non rifiuta le richieste: l'uso è a tua responsabilità.",
        textTemperature = 0.5,
        parts = 6
    )

    /** Nell'ordine in cui compaiono: dal più leggero al più pesante. */
    val all: List<LocalModel> = listOf(chat, coder, free)

    val default: LocalModel = coder

    /** File di modelli tolti dall'elenco (provati e scartati): si cancellano per liberare spazio. */
    val obsoleteFiles: List<String> = listOf(
        "SmolLM2-360M-Instruct-Q4_K_M.gguf",
        "SmolLM2-360M-Instruct-Q4_K_M.gguf.part",
        "SmolLM2-360M-Instruct-Q4_K_M.gguf.progress"
    )

    fun byId(id: String?): LocalModel = all.firstOrNull { it.id == id } ?: default
}
