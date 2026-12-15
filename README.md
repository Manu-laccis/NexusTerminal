# NexusTerminal
Dark Hacker Android Application

## Code Room
Editor di codice con assistente AI integrato. L'assistente ha due modalità, selezionabili
con un tocco (Code Room → Assistente, oppure Settings):

- **Online**: usa un servizio con API compatibile OpenAI (Groq, Gemini, OpenRouter, OpenAI e simili)
  con la tua chiave API. Risposte più veloci e nessun carico sul telefono. Si configura dall'app:
  indirizzo, chiave e modello (con elenco dei modelli del servizio).
- **Locale**: llama.cpp + Qwen2.5-Coder 0.5B Q4_K_M, circa 490 MB. Il modello si scarica una volta
  dall'app, poi funziona offline. Si carica in memoria solo in questa modalità: passando a Online
  viene scaricato dalla RAM.

Richiede Android 8.0+ a 64 bit (arm64-v8a). La chiave API resta salvata solo sul telefono.

### Editor
- Colori nel codice per JavaScript, Python, HTML, CSS, JSON e Markdown.
- Barra con i simboli difficili da scrivere sulla tastiera (parentesi, virgolette, tab...).
- Salvataggio automatico dei file nella memoria privata dell'app.

### Cosa si può eseguire
| File | Cosa succede |
|------|--------------|
| `.js` | Esecuzione in un WebView senza rete, con output di `console.log` e timeout di 10 s |
| `.py` | Esecuzione con Pyodide (Python in WebAssembly). Al primo avvio scarica circa 10 MB, serve internet |
| `.html` | Anteprima con JavaScript, console visibile e modalità a schermo intero |
| `.md` | Anteprima del Markdown |
| `.json` | Controllo e formattazione |

Dalle impostazioni si può bloccare la rete dell'anteprima HTML e nascondere la console.

## Altre schermate
- **Home**: stato reale della rete, dell'assistente AI e numero di file.
- **Search**: cerca nei nomi e nel contenuto dei file, un tocco apre il file nell'editor.
- **Alerts**: notifiche generate dagli eventi dell'app (modello scaricato, errori di esecuzione).
- **Settings**: opzioni dell'anteprima HTML (salvate sul telefono) e gestione del modello AI.
