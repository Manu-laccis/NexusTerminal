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
    /** Selezione delle parole più probabili nelle risposte a parole (Qwen consiglia 0,8). */
    val topP: Double = 0.9,
    /** Massimo di parole (token) nelle risposte senza codice: più basso per chi deve rispondere in breve. */
    val textTokens: Int = ModelSpec.TEXT_NEW_TOKENS,
    /** Quanti token elabora in un colpo il motore: più basso = meno memoria di picco sui modelli grandi. */
    val batch: Int = 512,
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
        // Q5_K_M al posto di Q4_0: su un modello da 0,5B la quantizzazione Q4_0 è molto più
        // imprecisa (risposte senza senso, ripetizioni, italiano sbagliato).
        file = "qwen2.5-0.5b-instruct-q5_k_m.gguf",
        url = "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/" +
            "qwen2.5-0.5b-instruct-q5_k_m.gguf",
        sizeLabel = "circa 520 MB",
        sizeBytes = 522_000_000L,
        minValidBytes = 480_000_000L,
        about = "Leggero e veloce, per chiacchierare e scherzare. Capisce bene l'italiano, " +
            "ma non è specializzato sul codice.",
        // Istruzioni in inglese: i modelli Qwen le seguono meglio. Valori di campionamento vicini
        // a quelli consigliati da Qwen (temperatura 0,7, top_p 0,8, ripetizioni 1,05).
        system = "You are Nexus, a friendly assistant. Always reply in Italian, using only " +
            "Latin letters (never Chinese or other alphabets), in one or two short, natural " +
            "sentences. Answer exactly what the user says. Never repeat yourself or the " +
            "previous answer.",
        textTemperature = 0.5,
        repeatPenalty = 1.1,
        topP = 0.8,
        // Deve rispondere in una o due frasi: 120 token bastano e non si perde tempo se divaga.
        textTokens = 120,
        historyChars = 600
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
        textTemperature = 0.3
    )

    val free = LocalModel(
        id = FREE_ID,
        title = "SENZA FILTRI",
        name = "Qwen2.5 1.5B senza filtri",
        // Q5_K_M al posto di Q4_K_S: la modifica "senza filtri" peggiora già un poco il modello,
        // quindi conviene una quantizzazione più precisa.
        file = "Qwen2.5-1.5B-Instruct-abliterated.Q5_K_M.gguf",
        url = "https://huggingface.co/mradermacher/Qwen2.5-1.5B-Instruct-abliterated-GGUF/resolve/main/" +
            "Qwen2.5-1.5B-Instruct-abliterated.Q5_K_M.gguf",
        sizeLabel = "circa 1,2 GB",
        sizeBytes = 1_200_000_000L,
        minValidBytes = 1_050_000_000L,
        about = "Il più potente ma anche il più pesante: sui telefoni vecchi può essere lento. " +
            "Versione modificata da terzi che non rifiuta le richieste: l'uso è a tua responsabilità.",
        system = "You are Nexus, a helpful assistant and programming expert. " +
            "Always reply in Italian, briefly and precisely. For code, give a one-sentence " +
            "explanation, then the code in a ``` block with the language name. " +
            "For any other question, reply in plain text without code. Use only Latin letters " +
            "(never Chinese or other alphabets) and never repeat yourself.",
        textTemperature = 0.5,
        repeatPenalty = 1.08,
        topP = 0.8,
        // Il modello da 1,2 GB è il più pesante: lotti più piccoli, meno memoria di picco.
        batch = 256,
        parts = 6
    )

    /** Nell'ordine in cui compaiono: dal più leggero al più pesante. */
    val all: List<LocalModel> = listOf(chat, coder, free)

    val default: LocalModel = coder

    /** File di modelli tolti dall'elenco (provati e scartati): si cancellano per liberare spazio. */
    val obsoleteFiles: List<String> = listOf(
        "SmolLM2-360M-Instruct-Q4_K_M.gguf",
        "SmolLM2-360M-Instruct-Q4_K_M.gguf.part",
        "SmolLM2-360M-Instruct-Q4_K_M.gguf.progress",
        // Quantizzazioni sostituite da versioni più precise (risposte migliori).
        "qwen2.5-0.5b-instruct-q4_0.gguf",
        "qwen2.5-0.5b-instruct-q4_0.gguf.part",
        "qwen2.5-0.5b-instruct-q4_0.gguf.progress",
        "Qwen2.5-1.5B-Instruct-abliterated.Q4_K_S.gguf",
        "Qwen2.5-1.5B-Instruct-abliterated.Q4_K_S.gguf.part",
        "Qwen2.5-1.5B-Instruct-abliterated.Q4_K_S.gguf.progress"
    )

    fun byId(id: String?): LocalModel = all.firstOrNull { it.id == id } ?: default
}
