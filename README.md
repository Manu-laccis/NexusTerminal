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

### Come un mini computer Windows
- **Prompt:** di partenza è in stile cmd (`C:\Nexus\Code>`; la casa è `C:\Users\Nexus`, i file del telefono `D:\`). `tema nexus` torna al classico, `tema win` a quello Windows.
- **Comandi:** `dir`, `copy`, `xcopy`, `move`, `ren`, `del`, `type`, `md`, `rd /s`, `tree`, `cd..`, `findstr`, `where`, `ver`, `systeminfo`, `ipconfig`, `tasklist`, `taskkill /PID n`, `notepad`. Sono tradotti sui comandi di Android: le opzioni con la barra (`/y`, `/q`) si ignorano e i percorsi si scrivono con `/` (la `\` è un carattere speciale della shell).
- **Esplora file:** scheda FILE nella Code Room, con le unità C: (codici, casa) e D: (telefono, dopo OVERDRIVE). Tocca per aprire, tieni premuto (o ⋮) per copiare, spostare, rinominare, eliminare.

### Terminale più vero
- **In background:** le shell restano vive anche se esci dall'app o spegni lo schermo, grazie a un servizio in primo piano con una notifica "Terminale attivo" (tasto Chiudi per spegnere tutte le finestre).
- **Script:** `./script` non funziona su Android (vieta di eseguire file dell'app). `run script` legge la riga `#!` e usa Python, Node, `sh` oppure Alpine (dopo `alpine install`).
- **Programmi veri:** `awk`, `less` e `vi` girano dentro Alpine, nella cartella corrente; senza Alpine `vi` apre l'editor dell'app.
