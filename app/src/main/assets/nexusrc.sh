# Nexus Terminal - configurazione della shell.
# L'app riscrive questo file a ogni avvio: le tue modifiche vanno in ~/.nexus_utente
# (se esiste viene letto alla fine). Solo sintassi POSIX, per funzionare con la shell di Android.

NX_US=$(printf '\037')

# ----------------------------------------------------------------------------- prompt

nx_ps() {
    case $PWD in
        "$NEXUS_CODE") printf 'code' ;;
        "$HOME") printf '~' ;;
        "$NEXUS_CODE"/*) printf 'code/%s' "${PWD#"$NEXUS_CODE"/}" ;;
        "$HOME"/*) printf '~/%s' "${PWD#"$HOME"/}" ;;
        *) printf '%s' "$PWD" ;;
    esac
}

PS1='nexus:$(nx_ps) $ '

# ----------------------------------------------------------------------------- comodi

alias ll='ls -l'
alias la='ls -la'
ls --color=auto -d / >/dev/null 2>&1 && alias ls='ls --color=auto'
command -v clear >/dev/null 2>&1 || clear() { printf '\033[H\033[2J'; }
cls() { clear; }

# ----------------------------------------------------------------------------- ponte con l'app

# Uso: nx_call verbo [argomenti...]
# Manda una richiesta all'app (che esegue Python, JavaScript, l'assistente...) e mostra
# l'uscita man mano che arriva. Il valore restituito e' il codice di uscita del comando.
nx_call() {
    if [ ! -p "$NEXUS_IPC/req" ] || [ ! -p "$NEXUS_RSP" ]; then
        echo "nexus: il ponte con l'app non risponde" >&2
        return 127
    fi
    _nx_verb=$1
    shift
    _nx_in=""
    if [ ! -t 0 ]; then
        # Se qualcuno scrive nel comando con una pipe (cat a.py | ai ...), il testo va all'app.
        _nx_in="$NEXUS_IPC/in.$NEXUS_SID"
        cat > "$_nx_in"
    fi
    _nx_line="$_nx_verb$NX_US$NEXUS_SID$NX_US$PWD$NX_US$_nx_in"
    for _nx_a in "$@"; do
        case $_nx_a in
            *"
"*)
                echo "nexus: gli argomenti su piu' righe non sono supportati" >&2
                return 2
                ;;
        esac
        _nx_line="$_nx_line$NX_US$_nx_a"
    done
    if [ "${#_nx_line}" -gt 3500 ]; then
        echo "nexus: comando troppo lungo" >&2
        return 2
    fi
    printf '%s\n' "$_nx_line" > "$NEXUS_IPC/req"
    cat "$NEXUS_RSP"
    _nx_st=1
    read _nx_st < "$NEXUS_ST" 2>/dev/null
    case $_nx_st in
        '' | *[!0-9]*) _nx_st=1 ;;
    esac
    return "$_nx_st"
}

# ----------------------------------------------------------------------------- Python

nx_repl() {
    nx_call pyreset
    nx_call pyver
    echo 'Scrivi exit() o premi CTRL+D per uscire.'
    _nx_p='>>> '
    while :; do
        printf '%s' "$_nx_p"
        IFS= read -r _nx_l || {
            echo
            break
        }
        nx_call pyline "$_nx_l"
        case $? in
            2) _nx_p='... ' ;;
            3) break ;;
            *) _nx_p='>>> ' ;;
        esac
    done
    nx_call pyreset
    return 0
}

python() {
    case $1 in
        '')
            if [ -t 0 ]; then
                nx_repl
            else
                nx_call pyrun -
            fi
            ;;
        -c)
            if [ $# -lt 2 ]; then
                echo 'uso: python -c "codice"' >&2
                return 2
            fi
            _nx_code="$NEXUS_IPC/c.$NEXUS_SID"
            printf '%s\n' "$2" > "$_nx_code"
            shift 2
            nx_call pyc "$_nx_code" "$@"
            ;;
        -V | --version)
            nx_call pyver
            ;;
        -h | --help)
            echo 'uso: python [file.py [argomenti]] | python -c "codice" | python (console interattiva)'
            ;;
        -*)
            echo "python: opzione non supportata: $1" >&2
            return 2
            ;;
        *)
            nx_call pyrun "$@"
            ;;
    esac
}
python3() { python "$@"; }
py() { python "$@"; }

pkg() { nx_call pkg "$@"; }
pip() {
    if [ "$1" = install ]; then
        shift
        pkg install "$@"
    else
        pkg "$@"
    fi
}

# ----------------------------------------------------------------------------- JavaScript

node() {
    case $1 in
        '')
            echo 'uso: node file.js | node -e "codice"' >&2
            return 2
            ;;
        -e)
            if [ $# -lt 2 ]; then
                echo 'uso: node -e "codice"' >&2
                return 2
            fi
            _nx_code="$NEXUS_IPC/c.$NEXUS_SID"
            printf '%s\n' "$2" > "$_nx_code"
            nx_call nodec "$_nx_code"
            ;;
        -*)
            echo "node: opzione non supportata: $1" >&2
            return 2
            ;;
        *)
            nx_call node "$@"
            ;;
    esac
}
js() { node "$@"; }

# ----------------------------------------------------------------------------- editor e assistente

edit() {
    if [ $# -lt 1 ]; then
        echo 'uso: edit file' >&2
        return 2
    fi
    nx_call edit "$1"
}
nano() { edit "$@"; }
vi() { edit "$@"; }
vim() { edit "$@"; }

ai() {
    if [ $# -eq 0 ] && [ -t 0 ]; then
        echo 'uso: ai domanda   (anche: cat file.py | ai cosa fa?)' >&2
        return 2
    fi
    nx_call ai "$*"
}

# ----------------------------------------------------------------------------- rete e file del telefono

curl() { nx_call curl "$@"; }
wget() { nx_call wget "$@"; }
storage() { nx_call storage; }
overdrive() { storage; }

# ----------------------------------------------------------------------------- Alpine Linux (sperimentale)

# Un piccolo Linux (Alpine) dentro l'app, eseguito con proot. Dentro si installano programmi veri con apk.
NX_ALPINE="$HOME/alpine"
NX_ALPINE_URL="https://dl-cdn.alpinelinux.org/alpine/latest-stable/releases/aarch64"

nx_alpine_ready() { [ -e "$NX_ALPINE/bin/busybox" ]; }

nx_alpine_install() {
    if nx_alpine_ready; then
        echo "alpine: gia' installato. Scrivi: alpine"
        return 0
    fi
    _nx_t="$TMPDIR/alpine-dl"
    rm -rf "$_nx_t"
    mkdir -p "$_nx_t" || return 1
    echo "alpine: cerco l'ultima versione..."
    wget "$NX_ALPINE_URL/latest-releases.yaml" -O "$_nx_t/latest.yaml"
    _nx_f=$(grep -o 'alpine-minirootfs-[0-9][0-9.]*-aarch64\.tar\.gz' "$_nx_t/latest.yaml" 2>/dev/null | head -1)
    if [ -z "$_nx_f" ]; then
        echo "alpine: versione non trovata (rete assente?)" >&2
        rm -rf "$_nx_t"
        return 1
    fi
    echo "alpine: scarico $_nx_f"
    wget "$NX_ALPINE_URL/$_nx_f" -O "$_nx_t/$_nx_f"
    if [ ! -s "$_nx_t/$_nx_f" ]; then
        echo "alpine: download non riuscito" >&2
        rm -rf "$_nx_t"
        return 1
    fi
    _nx_sum=$(sed -n "/iso: $_nx_f/,/sha256:/p" "$_nx_t/latest.yaml" | grep 'sha256:' | head -1 | sed 's/.*sha256: *//')
    if [ -n "$_nx_sum" ] && command -v sha256sum >/dev/null 2>&1; then
        _nx_got=$(sha256sum "$_nx_t/$_nx_f" | cut -d' ' -f1)
        if [ "$_nx_got" != "$_nx_sum" ]; then
            echo "alpine: il file scaricato non e' valido (impronta diversa), annullato" >&2
            rm -rf "$_nx_t"
            return 1
        fi
        echo "alpine: impronta SHA-256 controllata"
    else
        echo "alpine: impronta non controllabile, procedo senza"
    fi
    echo "alpine: estraggo..."
    rm -rf "$NX_ALPINE"
    mkdir -p "$NX_ALPINE"
    (gzip -dc "$_nx_t/$_nx_f" | tar -xf - -C "$NX_ALPINE") >/dev/null 2>&1
    nx_alpine_ready || tar -xzf "$_nx_t/$_nx_f" -C "$NX_ALPINE" >/dev/null 2>&1
    if ! nx_alpine_ready; then
        echo "alpine: estrazione non riuscita" >&2
        rm -rf "$_nx_t"
        return 1
    fi
    mkdir -p "$NX_ALPINE/etc" "$NX_ALPINE/tmp" "$NX_ALPINE/proc" "$NX_ALPINE/sys" "$NX_ALPINE/dev" "$NX_ALPINE/root" "$NX_ALPINE/sdcard"
    printf 'nameserver 8.8.8.8\nnameserver 1.1.1.1\n' > "$NX_ALPINE/etc/resolv.conf"
    rm -rf "$_nx_t"
    echo "alpine: installato. Scrivi: alpine   (poi, dentro: apk add git)"
}

# Esegue un comando dentro Alpine (senza argomenti apre una shell).
nx_alpine_run() {
    if ! nx_alpine_ready; then
        echo "alpine: non installato. Scrivi: alpine install" >&2
        return 1
    fi
    if [ ! -f "$NEXUS_LIB/libproot.so" ]; then
        echo "alpine: proot non trovato in questa versione dell'app" >&2
        return 1
    fi
    [ $# -eq 0 ] && set -- /bin/sh -l
    if ls /storage/emulated/0 >/dev/null 2>&1; then
        (
            export PROOT_LOADER="$NEXUS_LIB/libproot-loader.so" PROOT_TMP_DIR="$TMPDIR" PROOT_NO_SECCOMP=1
            exec "$NEXUS_LIB/libproot.so" --link2symlink --kill-on-exit -0 -r "$NX_ALPINE" \
                -b /dev -b /proc -b /sys -b /storage/emulated/0:/sdcard -w /root \
                /usr/bin/env -i HOME=/root TERM="${TERM:-xterm-256color}" LANG=C.UTF-8 \
                PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin "$@"
        )
    else
        (
            export PROOT_LOADER="$NEXUS_LIB/libproot-loader.so" PROOT_TMP_DIR="$TMPDIR" PROOT_NO_SECCOMP=1
            exec "$NEXUS_LIB/libproot.so" --link2symlink --kill-on-exit -0 -r "$NX_ALPINE" \
                -b /dev -b /proc -b /sys -w /root \
                /usr/bin/env -i HOME=/root TERM="${TERM:-xterm-256color}" LANG=C.UTF-8 \
                PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin "$@"
        )
    fi
    _nx_rc=$?
    if [ "$_nx_rc" = 126 ]; then
        echo "alpine: Android ha bloccato proot su questo telefono (codice 126)" >&2
    fi
    return "$_nx_rc"
}

alpine() {
    case $1 in
        install) nx_alpine_install ;;
        remove)
            chmod -R u+rwX "$NX_ALPINE" 2>/dev/null
            rm -rf "$NX_ALPINE" && echo "alpine: rimosso"
            ;;
        status)
            if nx_alpine_ready; then
                echo "alpine: installato ($(du -sh "$NX_ALPINE" 2>/dev/null | cut -f1))"
            else
                echo "alpine: non installato"
            fi
            ;;
        -h | --help | help)
            echo 'uso: alpine install | alpine | alpine comando... | alpine status | alpine remove'
            ;;
        *) nx_alpine_run "$@" ;;
    esac
}

# ----------------------------------------------------------------------------- aiuto

nexus() {
    cat <<'EOF'
Nexus Terminal - comandi in piu'
  python [file] [arg]    esegue Python (senza file: console interattiva)
  python -c "codice"     esegue una riga di Python
  node file.js           esegue JavaScript (senza rete, 10 secondi al massimo)
  edit file              apre il file nell'editor (solo la cartella del codice)
  ai domanda             chiede all'assistente; con una pipe gli passi anche un file:
                         cat main.py | ai trova l'errore
  pkg install nome       installa un pacchetto Python puro da PyPI (anche: pkg list, pkg remove)
  curl URL [-o file]     scarica e mostra una pagina (o la salva); funziona anche con le pipe
  wget URL [-O file]     scarica un file nella cartella corrente
  storage                stato dello sblocco OVERDRIVE (file del telefono in /sdcard)
  alpine install         (sperimentale) scarica un piccolo Linux Alpine dentro l'app
  alpine                 apre la shell di Alpine; dentro: apk add git, apk add vim ...
  sh script.sh           esegue uno script (./script non funziona su Android)
Tasti: CTRL+C ferma un programma, CTRL+D esce, frecce e TAB nella barra sotto.
La cartella di partenza e' quella dei tuoi codici (nell'editor sono gli stessi file).
EOF
}
help() { nexus; }

# ----------------------------------------------------------------------------- avvio

if [ -z "$NX_BANNER" ]; then
    NX_BANNER=1
    printf '\033[1mNexus Terminal\033[0m - scrivi \033[1mnexus\033[0m per i comandi\n'
    if [ "$NEXUS_FILES" = 1 ]; then
        printf '\033[32mOVERDRIVE attivo\033[0m - i file del telefono sono in /sdcard\n'
    else
        printf 'OVERDRIVE bloccato - tocca SBLOCCA in alto per i file del telefono\n'
    fi
fi

[ -r "$HOME/.nexus_utente" ] && . "$HOME/.nexus_utente"
