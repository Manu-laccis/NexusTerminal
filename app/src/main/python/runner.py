import code as _code
import ctypes
import io
import os
import sys
import threading
import time
import traceback

# Separatore degli argomenti passati dal terminale (carattere "unit separator").
_US = "\x1f"

# Un solo programma Python alla volta: stdout e stderr sono globali.
_lock = threading.Lock()
_active = {"tid": None}
_repl = {"console": None}


_real_sleep = time.sleep


def _sleep(seconds):
    """time.sleep a piccoli passi: CTRL+C dal terminale lo ferma subito."""
    end = time.monotonic() + max(0.0, float(seconds))
    while True:
        left = end - time.monotonic()
        if left <= 0:
            return
        _real_sleep(min(left, 0.05))


time.sleep = _sleep


def _async_raise(tid, exc):
    ctypes.pythonapi.PyThreadState_SetAsyncExc(
        ctypes.c_ulong(tid), ctypes.py_object(exc)
    )


def _kill(thread):
    _async_raise(thread.ident, TimeoutError)


def interrupt():
    """CTRL+C dal terminale: ferma il programma in corso. Restituisce True se ce n'era uno."""
    tid = _active["tid"]
    if tid is None:
        return False
    _async_raise(tid, KeyboardInterrupt)
    return True


class _Sink:
    """Flusso di testo che scrive subito su un oggetto Java con il metodo write(String)."""

    encoding = "utf-8"
    errors = "replace"

    def __init__(self, sink):
        self._sink = sink

    def write(self, text):
        if text:
            try:
                self._sink.write(text)
            except UnicodeError:
                self._sink.write(text.encode("utf-8", "replace").decode("utf-8"))
        return len(text)

    def flush(self):
        pass

    def isatty(self):
        return False

    def writable(self):
        return True


def _safe_write(out, text):
    try:
        out.write(text)
    except BaseException:
        pass


def run(code, timeout=20):
    """Esegue il codice dell'editor e restituisce (ok, output)."""
    out = io.StringIO()
    state = {"ok": True}

    def target():
        old = (sys.stdout, sys.stderr, sys.stdin)
        sys.stdout = sys.stderr = out
        sys.stdin = io.StringIO("")
        try:
            exec(compile(code, "<codice>", "exec"), {"__name__": "__main__"})
        except SystemExit:
            pass
        except BaseException:
            state["ok"] = False
            etype, err, tb = sys.exc_info()
            if tb is not None and tb.tb_next is not None:
                tb = tb.tb_next  # nasconde il frame interno di exec
            out.write("".join(traceback.format_exception(etype, err, tb)))
        finally:
            sys.stdout, sys.stderr, sys.stdin = old

    with _lock:
        t = threading.Thread(target=target, daemon=True)
        t.start()
        t.join(timeout)
        if t.is_alive():
            _kill(t)
            t.join(2)
            state["ok"] = False
            out.write("\nInterrotto: superato il tempo massimo (%d s)\n" % timeout)

    text = out.getvalue()
    if len(text) > 30000:
        text = text[:30000] + "\n... output troncato"
    return state["ok"], text


def run_script(source, path, argv_joined, cwd, sink, timeout=120, stdin_text=""):
    """Esegue un file dal terminale scrivendo l'output in tempo reale su sink.

    Restituisce il codice di uscita: 0 = ok, 1 = errore, 124 = tempo scaduto, 130 = interrotto.
    """
    out = _Sink(sink)
    status = {"code": 0}
    argv = [path] + [a for a in (argv_joined or "").split(_US) if a]

    def target():
        old = (sys.stdout, sys.stderr, sys.stdin, sys.argv, list(sys.path))
        sys.stdout = sys.stderr = out
        sys.stdin = io.StringIO(stdin_text or "")
        sys.argv = argv
        folder = os.path.dirname(path)
        if folder and folder not in sys.path:
            sys.path.insert(0, folder)
        try:
            if cwd and os.path.isdir(cwd):
                os.chdir(cwd)
            exec(
                compile(source, path, "exec"),
                {"__name__": "__main__", "__file__": path},
            )
        except SystemExit as e:
            c = e.code
            if isinstance(c, str):
                _safe_write(out, c + "\n")
                status["code"] = 1
            elif c is None:
                status["code"] = 0
            else:
                try:
                    status["code"] = int(c)
                except (TypeError, ValueError):
                    status["code"] = 1
        except KeyboardInterrupt:
            status["code"] = 130
            _safe_write(out, "\nInterrotto\n")
        except BaseException:
            status["code"] = 1
            etype, err, tb = sys.exc_info()
            if tb is not None and tb.tb_next is not None:
                tb = tb.tb_next  # nasconde il frame interno di exec
            _safe_write(out, "".join(traceback.format_exception(etype, err, tb)))
        finally:
            sys.stdout, sys.stderr, sys.stdin, sys.argv = old[:4]
            sys.path[:] = old[4]

    with _lock:
        t = threading.Thread(target=target, daemon=True)
        t.start()
        _active["tid"] = t.ident
        try:
            t.join(timeout)
            if t.is_alive():
                _kill(t)
                t.join(2)
                status["code"] = 124
                _safe_write(out, "\nInterrotto: superato il tempo massimo (%d s)\n" % timeout)
        finally:
            _active["tid"] = None
    return status["code"]


def run_inline(source, argv_joined, cwd, sink, timeout=60, stdin_text=""):
    """python -c "codice": come run_script ma senza file."""
    return run_script(source, "-c", argv_joined, cwd, sink, timeout, stdin_text)


def version():
    return "Python %d.%d.%d (Chaquopy)\n" % tuple(sys.version_info[:3])


def repl_reset():
    _repl["console"] = None


def repl_line(line, cwd, sink):
    """Una riga del REPL di Python (che ricorda le variabili tra una riga e l'altra).

    Restituisce 0 = eseguita, 2 = servono altre righe (blocco incompleto), 3 = uscita.
    """
    out = _Sink(sink)
    with _lock:
        console = _repl["console"]
        if console is None:
            console = _code.InteractiveConsole({"__name__": "__main__"})
            _repl["console"] = console
        old = (sys.stdout, sys.stderr)
        sys.stdout = sys.stderr = out
        _active["tid"] = threading.get_ident()
        try:
            if cwd and os.path.isdir(cwd):
                os.chdir(cwd)
            more = console.push(line)
            return 2 if more else 0
        except SystemExit:
            _repl["console"] = None
            return 3
        except KeyboardInterrupt:
            console.resetbuffer()
            _safe_write(out, "\nKeyboardInterrupt\n")
            return 0
        finally:
            _active["tid"] = None
            sys.stdout, sys.stderr = old
