import asyncio
import builtins
import io
import os
import sys
import threading
import traceback

import _src_cache

_started = False
_lock = threading.Lock()
_last_error = ""

_orig_type = builtins.type
_orig_open = builtins.open
_orig_import = builtins.__import__
_builtin_fn_type = _orig_type(ord)


def _patched_type(*args):
    if len(args) == 1 and (args[0] is _orig_import or args[0] is _wrapped_import):
        return _builtin_fn_type
    return _orig_type(*args)


def _wrapped_import(name, globals=None, locals=None, fromlist=(), level=0):
    # Only keep _patched_type active while app / br_engine top-level shells load.
    # For EVERY other module (uuid, enum, aiohttp, httpx, requests, etc.),
    # use the 100% real builtins.type so stdlib metaclasses never break!
    if level == 0 and name in ("app", "br_engine"):
        prev_type = builtins.type
        builtins.type = _patched_type
        try:
            return _orig_import(name, globals, locals, fromlist, level)
        finally:
            builtins.type = prev_type
    # While importing any other module (including when called FROM inside app.py),
    # temporarily restore the real builtins.type!
    prev_type = builtins.type
    builtins.type = _orig_type
    try:
        return _orig_import(name, globals, locals, fromlist, level)
    finally:
        builtins.type = prev_type


def _patched_open(file, *args, **kwargs):
    if isinstance(file, (str, os.PathLike)):
        base = os.path.basename(os.fspath(file))
        if base in ("app.py", "br_engine.py"):
            mode = args[0] if args else kwargs.get("mode", "r")
            if isinstance(mode, str) and not any(m in mode for m in ("w", "a", "x", "+")):
                raw = _src_cache.get_bytes(base)
                if raw is not None:
                    if "b" in mode:
                        return io.BytesIO(raw)
                    enc = kwargs.get("encoding") or "utf-8"
                    err = kwargs.get("errors") or "strict"
                    return io.StringIO(raw.decode(enc, errors=err), newline=None)
    return _orig_open(file, *args, **kwargs)


def _install_patches():
    builtins.open = _patched_open
    builtins.__import__ = _wrapped_import


def get_last_error():
    return _last_error


def _run(data_dir):
    global _last_error
    try:
        if not sys.argv:
            sys.argv = ["app.py"]
        os.environ["PORT"] = "20002"
        os.environ["HOME"] = data_dir
        os.makedirs(os.path.join(data_dir, "teams"), exist_ok=True)
        _install_patches()
        import app as piy_app
        # Restore real builtins.type once app module is imported
        builtins.type = _orig_type
        piy_app.WEB_HOST = "127.0.0.1"
        piy_app.WEB_PORT = 20002
        piy_app.TEAMS_DIR = os.path.join(data_dir, "teams")
        piy_app.ACCOUNTS_FILE = os.path.join(data_dir, "accounts.json")
        piy_app.TOKEN_CACHE_FILE = os.path.join(data_dir, "token_cache.json")
        piy_app.DEVICES_FILE = os.path.join(data_dir, "devices.json")
        piy_app.GLORY_FILE = os.path.join(data_dir, "glory.json")
        piy_app.CLAN_HISTORY_FILE = os.path.join(data_dir, "clan_history.json")
        piy_app.USERS_FILE = os.path.join(data_dir, "users.json")
        piy_app.COUPONS_FILE = os.path.join(data_dir, "coupons.json")
        piy_app.NOTICES_FILE = os.path.join(data_dir, "notices.json")
        asyncio.run(piy_app.main())
    except BaseException:
        _last_error = traceback.format_exc()
        traceback.print_exc()


def start_in_thread(data_dir):
    global _started
    with _lock:
        if _started:
            return
        _started = True
        t = threading.Thread(target=_run, args=(data_dir,), daemon=True)
        t.start()
