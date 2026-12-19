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

## proot (Alpine nel terminale)

`app/src/main/jniLibs/arm64-v8a/libproot.so` e `libproot-loader.so` sono i file `proot` e `loader` del pacchetto
precompilato `proot-android-aarch64.tar.gz` del progetto
[green-green-avk/build-proot-android](https://github.com/green-green-avk/build-proot-android) (giugno 2023,
script sotto licenza MIT). [PRoot](https://proot-me.github.io/) è software libero (GPL-2.0 o successiva); il
programma è collegato staticamente a libtalloc (LGPL-3.0). I file sono usati senza modifiche.
SHA-256: `libproot.so` 297abc237247682a84a3fd4283b28f69506502b4b852faf71fd726fb5d955d60,
`libproot-loader.so` de0ace1adc76ab0555b3dbbfbff0e78c1ac14017b255262707867aea70c49437.
Alpine Linux si scarica a richiesta da dl-cdn.alpinelinux.org (comando `alpine install`).
