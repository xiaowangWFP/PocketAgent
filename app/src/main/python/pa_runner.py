import builtins
import ctypes
import json
import os
import sys
import threading
import traceback

_BLOCKED_MODULE_PREFIXES = (
    "java",
    "android",
    "com.pocketagent",
    "com.chaquo",
    "chaquopy",
)
_IGNORED_DIR_NAMES = {"__pycache__", ".git", ".trash"}
_MAX_OUTPUT_CHARS = 32_768
_MAX_SNAPSHOT_ENTRIES = 2_000
_MAX_CREATED_FILES = 20

_state_lock = threading.Lock()
_active_tid = None
_active_run_seq = 0


def _is_blocked_module(name):
    if not isinstance(name, str):
        return False
    norm = name.strip()
    for prefix in _BLOCKED_MODULE_PREFIXES:
        if norm == prefix or norm.startswith(prefix + "."):
            return True
    return False


def _make_restricted_import(orig_import):
    def _guarded_import(name, globals=None, locals=None, fromlist=(), level=0):
        if _is_blocked_module(name):
            raise PermissionError(
                f"安全拦截：Python 沙箱禁止访问 Java/Android 桥接与 PocketAgent 内部类 ({name})"
            )
        if fromlist and isinstance(name, str):
            for item in fromlist:
                if isinstance(item, str) and _is_blocked_module(f"{name}.{item}"):
                    raise PermissionError(
                        f"安全拦截：Python 沙箱禁止访问 Java/Android 桥接与 PocketAgent 内部类 ({name}.{item})"
                    )
        return orig_import(name, globals, locals, fromlist, level)

    return _guarded_import


class _BoundedWriter:
    def __init__(self, max_chars=_MAX_OUTPUT_CHARS):
        self._max_chars = max_chars
        self._parts = []
        self._len = 0
        self._truncated = False

    def write(self, data):
        if data is None:
            return 0
        text = str(data)
        if not text:
            return 0
        remaining = self._max_chars - self._len
        if remaining <= 0:
            self._truncated = True
            return len(text)
        if len(text) > remaining:
            self._parts.append(text[:remaining])
            self._len += remaining
            self._truncated = True
        else:
            self._parts.append(text)
            self._len += len(text)
        return len(text)

    def flush(self):
        return None

    def getvalue(self):
        out = "".join(self._parts)
        if self._truncated:
            out += f"\n...(输出超过 {self._max_chars} 字符已截断)"
        return out


def _snapshot_files(root_dir, max_depth=2, max_entries=_MAX_SNAPSHOT_ENTRIES):
    snap = {}
    if not root_dir or not os.path.isdir(root_dir):
        return snap
    norm_root = os.path.abspath(root_dir)
    base_depth = norm_root.rstrip(os.sep).count(os.sep)
    count = 0
    for dirpath, dirnames, filenames in os.walk(norm_root):
        depth = dirpath.rstrip(os.sep).count(os.sep) - base_depth
        dirnames[:] = [
            d for d in dirnames
            if d not in _IGNORED_DIR_NAMES and not d.startswith(".")
        ]
        if depth >= max_depth:
            dirnames[:] = []
        for fname in filenames:
            if fname.startswith(".") or fname.endswith(".pyc") or fname.endswith(".pyo"):
                continue
            fpath = os.path.join(dirpath, fname)
            try:
                st = os.stat(fpath)
                snap[fpath] = (st.st_mtime_ns, st.st_size)
                count += 1
                if count >= max_entries:
                    return snap
            except OSError:
                continue
    return snap


def _collect_changed_files(before_snap, after_snap):
    changed = []
    for path, meta in after_snap.items():
        if before_snap.get(path) != meta:
            changed.append((meta[0], path))
    changed.sort(key=lambda item: item[0], reverse=True)
    return [path for _, path in changed[:_MAX_CREATED_FILES]]


def cancel_active_thread(expected_run_id=None):
    with _state_lock:
        tid = _active_tid
        seq = _active_run_seq
    if tid is None:
        return False
    if expected_run_id is not None and seq != expected_run_id:
        return False
    try:
        res = ctypes.pythonapi.PyThreadState_SetAsyncExc(
            ctypes.c_ulong(tid),
            ctypes.py_object(TimeoutError),
        )
        if res > 1:
            ctypes.pythonapi.PyThreadState_SetAsyncExc(ctypes.c_ulong(tid), None)
            return False
        return res == 1
    except Exception:
        return False


def get_active_run_id():
    with _state_lock:
        return _active_run_seq


def run_code(code, working_dir, args_json="[]", env_json="{}"):
    global _active_tid, _active_run_seq

    stdout_buf = _BoundedWriter()
    stderr_buf = _BoundedWriter()
    exit_code = 0
    timed_out = False
    created_files = []

    try:
        args = json.loads(args_json) if args_json else []
        if not isinstance(args, list):
            args = []
        args = [str(a) for a in args]
    except Exception:
        args = []

    try:
        extra_env = json.loads(env_json) if env_json else {}
        if not isinstance(extra_env, dict):
            extra_env = {}
    except Exception:
        extra_env = {}

    orig_cwd = os.getcwd()
    orig_argv = sys.argv[:]
    orig_stdout = sys.stdout
    orig_stderr = sys.stderr
    orig_path = sys.path[:]
    orig_env = {}
    added_env_keys = []

    safe_wd = os.path.abspath(working_dir) if working_dir else orig_cwd
    if not os.path.isdir(safe_wd):
        os.makedirs(safe_wd, exist_ok=True)

    before_snap = _snapshot_files(safe_wd)

    orig_builtin_import = builtins.__import__
    guarded_import = _make_restricted_import(orig_builtin_import)
    restricted_builtins = dict(builtins.__dict__)
    restricted_builtins["__import__"] = guarded_import

    namespace = {
        "__name__": "__main__",
        "__file__": os.path.join(safe_wd, "<run_python>.py"),
        "__builtins__": restricted_builtins,
    }

    with _state_lock:
        _active_run_seq += 1
        _active_tid = threading.get_ident()

    try:
        os.chdir(safe_wd)
        if safe_wd not in sys.path:
            sys.path.insert(0, safe_wd)
        sys.argv = ["script.py", *args]
        sys.stdout = stdout_buf
        sys.stderr = stderr_buf
        builtins.__import__ = guarded_import

        for k, v in extra_env.items():
            key = str(k)
            if key in os.environ:
                orig_env[key] = os.environ[key]
            else:
                added_env_keys.append(key)
            os.environ[key] = str(v)

        compiled = compile(code, "<run_python>", "exec")
        exec(compiled, namespace)
    except SystemExit as exc:
        if exc.code is None:
            exit_code = 0
        elif isinstance(exc.code, int):
            exit_code = exc.code
        else:
            stderr_buf.write(str(exc.code) + "\n")
            exit_code = 1
    except TimeoutError:
        timed_out = True
        exit_code = 124
        stderr_buf.write("脚本执行超时，已强制中断。\n")
    except BaseException:
        exit_code = 1
        stderr_buf.write(traceback.format_exc())
    finally:
        with _state_lock:
            _active_tid = None
        builtins.__import__ = orig_builtin_import
        sys.stdout = orig_stdout
        sys.stderr = orig_stderr
        sys.argv = orig_argv
        sys.path[:] = orig_path
        for key, val in orig_env.items():
            os.environ[key] = val
        for key in added_env_keys:
            os.environ.pop(key, None)
        try:
            os.chdir(orig_cwd)
        except OSError:
            pass
        try:
            after_snap = _snapshot_files(safe_wd)
            created_files = _collect_changed_files(before_snap, after_snap)
        except Exception:
            created_files = []

    return json.dumps(
        {
            "exitCode": exit_code,
            "stdout": stdout_buf.getvalue(),
            "stderr": stderr_buf.getvalue(),
            "createdFiles": created_files,
            "timedOut": timed_out,
        },
        ensure_ascii=False,
    )


def get_runtime_info():
    packages = {}
    for mod_name in ("PIL", "numpy", "openpyxl", "bs4", "requests", "pypdf"):
        try:
            mod = __import__(mod_name)
            packages[mod_name] = getattr(mod, "__version__", "installed")
        except Exception:
            packages[mod_name] = None
    return json.dumps(
        {
            "pythonVersion": sys.version.split()[0],
            "packages": packages,
        },
        ensure_ascii=False,
    )
