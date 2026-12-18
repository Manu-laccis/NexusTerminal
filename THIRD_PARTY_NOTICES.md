# Componenti di terzi

## Termux: terminal-emulator e terminal-view

Il terminale della Code Room usa il motore di emulazione e la vista del terminale di
[Termux](https://github.com/termux/termux-app), versione v0.118.0:

- `app/src/main/java/com/termux/terminal/`: emulatore xterm, buffer, sessione con pseudoterminale (Java)
- `app/src/main/java/com/termux/view/`: vista del terminale, selezione del testo, gesti (Java)
- `app/src/main/cpp/termux.c`: creazione del processo con pseudoterminale (C, JNI)
- `app/src/main/res/drawable/text_select_handle_*_material.xml`: maniglie di selezione

Nel file `LICENSE.md` di Termux queste due librerie (`terminal-emulator` e `terminal-view`) sono
indicate come eccezione alla licenza GPLv3 dell'applicazione: derivano da
[Terminal Emulator for Android](https://github.com/jackpal/Android-Terminal-Emulator) e sono
rilasciate con la **Apache License 2.0** (testo in `third_party/termux/LICENSE-Apache-2.0.txt`).

Le modifiche rispetto all'originale sono minime: nei due file `textselection/*.java` l'import di `R`
punta alle risorse di questa app, e la libreria nativa è compilata con CMake invece che con ndk-build.

Prima di distribuire l'app ad altri conviene ricontrollare lo stato delle licenze nel repository di Termux.
