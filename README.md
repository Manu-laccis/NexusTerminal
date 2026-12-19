# NexusTerminal
Dark Hacker Android Application

## Code Room
Editor di codice con assistente AI integrato che gira **in locale** sul telefono
(llama.cpp + Qwen2.5-Coder 0.5B Q4_K_M, circa 490 MB). Il modello si scarica una volta
dall'app, poi tutto funziona offline. Richiede Android 8.0+ a 64 bit (arm64-v8a).

### Terminale
Tra Editor e Assistente c'è una vera shell di Android su uno pseudoterminale, con l'emulatore e la vista
di [Termux](https://github.com/termux/termux-app) (colori, CTRL/ALT, frecce, più finestre). Dalla shell si
raggiungono gli strumenti dell'app: `python` (file, `-c`, console), `node`, `edit`, `ai` (anche con una pipe:
`cat main.py | ai trova l'errore`), `curl`, `wget` e `storage` (sblocco dei file del telefono, OVERDRIVE).
Scrivi `nexus` per l'elenco. Non è Termux: non ci sono pacchetti (`apt`/`pkg`) e gli script si lanciano con
`sh script.sh`. Le licenze delle parti di terze parti sono in `THIRD_PARTY_NOTICES.md`.

`pkg install nome` scarica da PyPI i pacchetti Python puri (senza parti native) e li rende disponibili a `python`. Ogni file scaricato è controllato con l'impronta SHA-256 di PyPI.
I pacchetti di Termux (`apt`) non sono utilizzabili: Android non permette di eseguire programmi scaricati.

### Alpine (sperimentale)
`alpine install` scarica un piccolo Linux (Alpine, circa 4 MB, impronta SHA-256 controllata) in una cartella dell'app;
`alpine` apre la sua shell e dentro si installano programmi veri con `apk add` (git, vim, gcc...). Funziona con
[proot](https://proot-me.github.io/) inserito nell'APK come libreria nativa, perché Android vieta di eseguire
file scaricati. Non è verificato su tutti i telefoni: se Android lo blocca, il resto dell'app non cambia.
