# Nexus Terminal - configurazione della shell.
# L'app riscrive questo file a ogni avvio: le tue modifiche vanno in ~/.nexus_utente
# (se esiste viene letto alla fine). Solo sintassi POSIX, per funzionare con la shell di Android.

NX_US=$(printf '\037')

# ----------------------------------------------------------------------------- prompt

# Tema del prompt: win (stile cmd, C:\Nexus\Code>) oppure nexus (classico). Si cambia con: tema win | tema nexus
[ -r "$HOME/.nexus_tema" ] && NX_THEME=$(cat "$HOME/.nexus_tema")
case $NX_THEME in win | nexus) ;; *) NX_THEME=win ;; esac

nx_ps_nexus() {
    case $PWD in
        "$NEXUS_CODE") printf 'nexus:code $ ' ;;
        "$HOME") printf 'nexus:~ $ ' ;;
        "$NEXUS_CODE"/*) printf 'nexus:code/%s $ ' "${PWD#"$NEXUS_CODE"/}" ;;
        "$HOME"/*) printf 'nexus:~/%s $ ' "${PWD#"$HOME"/}" ;;
        *) printf 'nexus:%s $ ' "$PWD" ;;
    esac
}

# Percorso in stile Windows: il codice e' C:\Nexus\Code, la casa C:\Users\Nexus, il telefono D:\
nx_ps_win() {
    _nx_d=$PWD
    _nx_pre=''
    case $_nx_d in
        "$NEXUS_CODE" | "$NEXUS_CODE"/*)
            _nx_pre='C:\Nexus\Code'
            _nx_d=${_nx_d#"$NEXUS_CODE"}
            ;;
        "$HOME" | "$HOME"/*)
            _nx_pre='C:\Users\Nexus'
            _nx_d=${_nx_d#"$HOME"}
            ;;
        /sdcard | /sdcard/*)
            _nx_pre='D:'
            _nx_d=${_nx_d#/sdcard}
            ;;
        /storage/emulated/0 | /storage/emulated/0/*)
            _nx_pre='D:'
            _nx_d=${_nx_d#/storage/emulated/0}
            ;;
    esac
    _nx_d=$(printf '%s' "$_nx_d" | tr / '\\')
    if [ "$_nx_pre" = 'D:' ] && [ -z "$_nx_d" ]; then _nx_d='\'; fi
    if [ -z "$_nx_pre" ] && [ -z "$_nx_d" ]; then _nx_d='\'; fi
    printf '%s%s>' "$_nx_pre" "$_nx_d"
}

nx_ps() {
    if [ "$NX_THEME" = nexus ]; then nx_ps_nexus; else nx_ps_win; fi
}

tema() {
    case $1 in
        win | windows | cmd) NX_THEME=win ;;
        nexus | classico) NX_THEME=nexus ;;
        *)
            echo "uso: tema win | tema nexus   (ora: $NX_THEME)"
            return 0
            ;;
    esac
    echo "$NX_THEME" > "$HOME/.nexus_tema"
}

PS1='$(nx_ps)'


# Frecce su/giu' per la cronologia, TAB per completare (se la shell lo supporta).
(set -o emacs) 2>/dev/null && set -o emacs
HISTSIZE=1000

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

# Scorciatoie con l'assistente: explain file, fix file, review file
nx_ai_file() {
    _nx_q=$1
    shift
    if [ $# -lt 1 ] || [ ! -f "$1" ]; then
        echo "uso: $_nx_name file" >&2
        return 2
    fi
    cat "$1" | ai "$_nx_q"
}
explain() { _nx_name=explain nx_ai_file "Spiega cosa fa questo codice, in modo breve." "$@"; }
fix() { _nx_name=fix nx_ai_file "Trova gli errori e mostra il codice corretto." "$@"; }
review() { _nx_name=review nx_ai_file "Fai una revisione: problemi, rischi e miglioramenti, in breve." "$@"; }

# ----------------------------------------------------------------------------- rete e file del telefono

curl() { nx_call curl "$@"; }
wget() { nx_call wget "$@"; }
storage() { nx_call storage; }
overdrive() { storage; }

# ----------------------------------------------------------------------------- comandi in stile Windows

# Toglie dagli argomenti le opzioni alla Windows (/y /q /s ...) e lancia il comando di Android.
nx_win() {
    _nx_c=$1
    shift
    _nx_n=$#
    while [ "$_nx_n" -gt 0 ]; do
        _nx_a=$1
        shift
        _nx_n=$((_nx_n - 1))
        case $_nx_a in
            /[a-zA-Z]) ;;
            *) set -- "$@" "$_nx_a" ;;
        esac
    done
    "$_nx_c" "$@"
}

alias cd..='cd ..'
chdir() { cd "$@"; }

dir() {
    _nx_p=''
    _nx_k=l
    for _nx_a in "$@"; do
        case $_nx_a in
            /[bB]) _nx_k=b ;;
            /[sS]) _nx_k=s ;;
            /[a-zA-Z]) ;;
            *) _nx_p=$_nx_a ;;
        esac
    done
    [ -n "$_nx_p" ] || _nx_p=.
    if [ ! -e "$_nx_p" ]; then
        echo "File non trovato: $_nx_p" >&2
        return 1
    fi
    case $_nx_k in
        b) ls -1A "$_nx_p" ;;
        s) ls -lR "$_nx_p" ;;
        *)
            printf ' Cartella di %s\n\n' "$(nx_ps_win | sed 's/>$//')"
            ls -la "$_nx_p"
            ;;
    esac
}

copy() { nx_win cp "$@"; }
xcopy() { nx_win cp -r "$@"; }
move() { nx_win mv "$@"; }
ren() { nx_win mv "$@"; }
rename() { nx_win mv "$@"; }
del() { nx_win rm "$@"; }
erase() { nx_win rm "$@"; }
type() { nx_win cat "$@"; }
md() { nx_win mkdir -p "$@"; }
rd() {
    _nx_rr=0
    for _nx_a in "$@"; do
        case $_nx_a in /[sS]) _nx_rr=1 ;; esac
    done
    if [ "$_nx_rr" = 1 ]; then nx_win rm -rf "$@"; else nx_win rmdir "$@"; fi
}
findstr() { nx_win grep "$@"; }
where() { command -v "$@"; }
notepad() { edit "$@"; }

tree() {
    find "${1:-.}" 2>/dev/null | sed -e 's|[^/]*/|  |g'
}

ver() {
    echo "Nexus Terminal - Android $(getprop ro.build.version.release 2>/dev/null)"
}

systeminfo() {
    echo "Dispositivo:      $(getprop ro.product.manufacturer 2>/dev/null) $(getprop ro.product.model 2>/dev/null)"
    echo "Android:          $(getprop ro.build.version.release 2>/dev/null) (API $(getprop ro.build.version.sdk 2>/dev/null))"
    echo "Processore:       $(getprop ro.product.cpu.abi 2>/dev/null)"
    echo "Memoria totale:   $(grep MemTotal /proc/meminfo 2>/dev/null | sed 's/MemTotal: *//')"
    echo "Utente:           $(id -un 2>/dev/null)"
    echo "Cartella codici:  $NEXUS_CODE"
}

ipconfig() {
    ifconfig 2>/dev/null || ip addr 2>/dev/null || echo "ipconfig: Android non permette di leggere le informazioni di rete"
}

tasklist() { ps -A 2>/dev/null || ps; }

taskkill() {
    _nx_sig=-15
    for _nx_a in "$@"; do
        case $_nx_a in /[fF]) _nx_sig=-9 ;; esac
    done
    for _nx_a in "$@"; do
        case $_nx_a in
            '' | *[!0-9]*) ;;
            *) kill "$_nx_sig" "$_nx_a" ;;
        esac
    done
}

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
# Con NX_HERE=1 la cartella corrente e' visibile e resta quella di lavoro (serve per awk, less, ...).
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
    set -- /usr/bin/env -i HOME=/root TERM="${TERM:-xterm-256color}" LANG=C.UTF-8 \
        PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin "$@"
    _nx_wd=/root
    if [ -n "$NX_HERE" ]; then
        _nx_wd=$PWD
    fi
    set -- -w "$_nx_wd" "$@"
    if [ -n "$NX_HERE" ]; then
        case $PWD in
            /sdcard | /sdcard/*) ;;
            *) set -- -b "$PWD" "$@" ;;
        esac
    fi
    if ls /storage/emulated/0 >/dev/null 2>&1; then
        set -- -b /storage/emulated/0:/sdcard "$@"
    fi
    set -- "$NEXUS_LIB/libproot.so" --link2symlink --kill-on-exit -0 -r "$NX_ALPINE" -b /dev -b /proc -b /sys "$@"
    (
        export PROOT_LOADER="$NEXUS_LIB/libproot-loader.so" PROOT_TMP_DIR="$TMPDIR" PROOT_NO_SECCOMP=1
        exec "$@"
    )
    _nx_rc=$?
    if [ "$_nx_rc" = 126 ]; then
        echo "alpine: Android ha bloccato proot su questo telefono (codice 126)" >&2
    fi
    return "$_nx_rc"
}

# Come nx_alpine_run, ma nella cartella corrente.
nx_here() {
    NX_HERE=1
    nx_alpine_run "$@"
    _nx_hr=$?
    NX_HERE=
    return "$_nx_hr"
}

linux() { alpine "$@"; }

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

# Programmi veri che Android non ha: se Alpine e' installato girano li' dentro.
awk() { nx_here awk "$@"; }
less() { nx_here less "$@"; }
more() { nx_here less "$@"; }
vi() {
    if nx_alpine_ready; then nx_here vi "$@"; else edit "$@"; fi
}

# Android non esegue ./script: run legge la riga #! e usa Python, Node, sh oppure Alpine.
run() {
    if [ $# -lt 1 ]; then
        echo 'uso: run script [argomenti]   (come ./script: guarda la riga #! e sceglie il programma)' >&2
        return 2
    fi
    _nx_f=$1
    shift
    if [ ! -f "$_nx_f" ]; then
        echo "run: $_nx_f: file non trovato" >&2
        return 1
    fi
    _nx_l=''
    read -r _nx_l < "$_nx_f"
    _nx_i=''
    case $_nx_l in
        '#!'*) _nx_i=$(printf '%s' "$_nx_l" | sed -e 's/^#! *//' -e 's|^/usr/bin/env  *||' -e 's|^[^ ]*/||' -e 's/ .*//') ;;
    esac
    if [ -z "$_nx_i" ]; then
        case $_nx_f in
            *.py) _nx_i=python ;;
            *.js) _nx_i=node ;;
            *) _nx_i=sh ;;
        esac
    fi
    case $_nx_i in
        python | python3 | python3.*) python "$_nx_f" "$@" ;;
        node | nodejs) node "$_nx_f" "$@" ;;
        sh | ash | dash | mksh) sh "$_nx_f" "$@" ;;
        *)
            if nx_alpine_ready; then
                nx_here "$_nx_i" "$_nx_f" "$@"
            else
                echo "run: serve '$_nx_i'. Scrivi: alpine install, poi: alpine apk add $_nx_i" >&2
                return 127
            fi
            ;;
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
  explain|fix|review file  l'assistente legge il file e risponde (come: cat file | ai ...)
  pkg install nome       installa un pacchetto Python puro da PyPI (anche: pkg list, pkg remove)
  curl URL [-o file]     scarica e mostra una pagina (o la salva); funziona anche con le pipe
  wget URL [-O file]     scarica un file nella cartella corrente
  storage                stato dello sblocco OVERDRIVE (file del telefono in /sdcard)
  Come in Windows: dir, copy, move, del, ren, type, md, rd /s, tree, cd.., findstr, where, ver,
                         systeminfo, ipconfig, tasklist, taskkill /PID n, notepad file
  tema win | nexus       cambia il prompt (C:\Nexus\Code> oppure nexus:code $)
  run script [argomenti] come ./script (che Android non permette): usa la riga #! (python, node, sh, o Alpine)
  awk, less, vi          programmi veri: dopo alpine install girano dentro Alpine
  alpine install         (sperimentale) scarica un piccolo Linux Alpine dentro l'app
  linux / LINUX          Linux (Alpine) a tutti gli effetti: il tasto LINUX apre una finestra gia' dentro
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
    printf '\033[1mNexus Terminal\033[0m - scrivi \033[1mnexus\033[0m per i comandi (dir, copy, del... come in Windows)\n'
    if [ "$NEXUS_FILES" = 1 ]; then
        printf '\033[32mOVERDRIVE attivo\033[0m - i file del telefono sono in /sdcard\n'
    else
        printf 'OVERDRIVE bloccato - tocca SBLOCCA in alto per i file del telefono\n'
    fi
fi

[ -r "$HOME/.nexus_utente" ] && . "$HOME/.nexus_utente"

# Comando che l'app chiede di eseguire all'avvio della finestra (es. installare Alpine).
if [ -n "$NEXUS_AUTORUN" ]; then
    _nx_auto=$NEXUS_AUTORUN
    unset NEXUS_AUTORUN
    eval "$_nx_auto"
    case $_nx_auto in
        'alpine install') nx_alpine_ready && echo "Ora tocca LINUX per aprire una finestra dentro Alpine." ;;
    esac
fi
