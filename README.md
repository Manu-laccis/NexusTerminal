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

`pkg install nome` scarica da PyPI i pacchetti Python puri (senza parti native) e li rende disponibili a `python`. I pacchetti possono occupare al massimo 2 GB in totale (`pkg status` mostra lo spazio usato) e ogni file scaricato è controllato con l'impronta SHA-256 di PyPI.
I pacchetti di Termux (`apt`) non sono utilizzabili: Android non permette di eseguire programmi scaricati.
