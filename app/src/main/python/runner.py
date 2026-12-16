import ctypes
import io
import sys
import threading
import traceback


def _kill(thread):
    ctypes.pythonapi.PyThreadState_SetAsyncExc(
        ctypes.c_ulong(thread.ident), ctypes.py_object(TimeoutError)
    )


def run(code, timeout=20):
    """Esegue il codice e restituisce (ok, output)."""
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
