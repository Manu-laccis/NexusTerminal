cmake_minimum_required(VERSION 3.10)
project(nexusterm C)

# Libreria nativa del terminale (pseudoterminale): codice di Termux, licenza Apache 2.0.
# Vedi THIRD_PARTY_NOTICES.md.
add_library(termux SHARED termux.c)
target_compile_options(termux PRIVATE -std=c11 -Wall -Os -fno-stack-protector)
# Pagine da 16 KB (richieste dai telefoni nuovi con Android 15 o più recente).
target_link_options(termux PRIVATE -Wl,-z,max-page-size=16384 -Wl,--gc-sections)
