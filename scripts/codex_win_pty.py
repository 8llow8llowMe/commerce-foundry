"""Windows virtual console for background Codex terminal inspection."""

from contextlib import ExitStack
import ctypes as C
from ctypes import wintypes as W
import os
import subprocess
from threading import Thread


class Coord(C.Structure):
    _fields_ = [("x", C.c_short), ("y", C.c_short)]


class StartupInfo(C.Structure):
    _fields_ = [
        ("cb", W.DWORD), ("reserved", W.LPWSTR), ("desktop", W.LPWSTR), ("title", W.LPWSTR),
        ("x", W.DWORD), ("y", W.DWORD), ("x_size", W.DWORD), ("y_size", W.DWORD),
        ("x_chars", W.DWORD), ("y_chars", W.DWORD), ("fill", W.DWORD), ("flags", W.DWORD),
        ("show", W.WORD), ("reserved_size", W.WORD), ("reserved_buffer", C.c_void_p),
        ("stdin", W.HANDLE), ("stdout", W.HANDLE), ("stderr", W.HANDLE),
    ]


class StartupInfoEx(C.Structure):
    _fields_ = [("info", StartupInfo), ("attributes", C.c_void_p)]


class ProcessInfo(C.Structure):
    _fields_ = [("process", W.HANDLE), ("thread", W.HANDLE), ("pid", W.DWORD), ("tid", W.DWORD)]


class SmallRect(C.Structure):
    _fields_ = [("left", C.c_short), ("top", C.c_short), ("right", C.c_short), ("bottom", C.c_short)]


class ScreenInfo(C.Structure):
    _fields_ = [("size", Coord), ("cursor", Coord), ("attrs", W.WORD), ("view", SmallRect), ("max_size", Coord)]


class KeyEvent(C.Structure):
    _fields_ = [
        ("down", W.BOOL), ("repeat", W.WORD), ("code", W.WORD), ("scan", W.WORD),
        ("char", W.WCHAR), ("modifiers", W.DWORD),
    ]


class InputRecord(C.Structure):
    _fields_ = [("kind", W.WORD), ("key", KeyEvent)]


class Console:
    def __init__(self):
        if os.name != "nt":
            raise ValueError("Windows에서만 가상 콘솔을 사용할 수 있습니다")
        self.kernel = C.WinDLL("kernel32", use_last_error=True)

    def function(self, name, returns, *arguments):
        fn = getattr(self.kernel, name)
        fn.argtypes = arguments
        fn.restype = returns
        return fn

    def close(self, value):
        self.function("CloseHandle", W.BOOL, W.HANDLE)(value)

    def pipe(self):
        reader, writer = W.HANDLE(), W.HANDLE()
        create = self.function("CreatePipe", W.BOOL, C.POINTER(W.HANDLE), C.POINTER(W.HANDLE),
                               C.c_void_p, W.DWORD)
        if not create(C.byref(reader), C.byref(writer), None, 0):
            raise C.WinError(C.get_last_error())
        return reader, writer

    def open(self, name):
        create = self.function("CreateFileW", W.HANDLE, W.LPCWSTR, W.DWORD, W.DWORD,
                               C.c_void_p, W.DWORD, W.DWORD, W.HANDLE)
        handle = create(name, 0xC0000000, 3, None, 3, 0, None)
        if handle == C.c_void_p(-1).value:
            raise C.WinError(C.get_last_error())
        return handle

    def drain(self, handle):
        read = self.function("ReadFile", W.BOOL, W.HANDLE, C.c_void_p, W.DWORD,
                             C.POINTER(W.DWORD), C.c_void_p)
        buffer = C.create_string_buffer(8192)
        length = W.DWORD()
        while read(handle, buffer, len(buffer), C.byref(length), None) and length.value:
            pass

    def screen(self):
        info = ScreenInfo()
        length = W.DWORD()
        query = self.function("GetConsoleScreenBufferInfo", W.BOOL, W.HANDLE, C.POINTER(ScreenInfo))
        read = self.function("ReadConsoleOutputCharacterW", W.BOOL, W.HANDLE, W.LPWSTR, W.DWORD,
                             Coord, C.POINTER(W.DWORD))
        handle = self.open("CONOUT$")
        try:
            if not query(handle, C.byref(info)):
                raise C.WinError(C.get_last_error())
            line = C.create_unicode_buffer(info.size.x)
            lines = []
            for row in range(max(info.view.top - 100, 0),
                             min(max(info.view.bottom, info.cursor.y) + 1, info.size.y)):
                if read(handle, line, len(line), Coord(0, row), C.byref(length)):
                    text = line[:length.value].rstrip()
                    if text:
                        lines.append(text)
            return "\n".join(lines)
        finally:
            self.close(handle)

    def send(self, text):
        from time import sleep

        user = C.WinDLL("user32", use_last_error=True)
        user.VkKeyScanW.argtypes, user.VkKeyScanW.restype = (W.WCHAR,), C.c_short
        user.MapVirtualKeyW.argtypes, user.MapVirtualKeyW.restype = (W.UINT, W.UINT), W.UINT
        write = self.function("WriteConsoleInputW", W.BOOL, W.HANDLE, C.POINTER(InputRecord),
                              W.DWORD, C.POINTER(W.DWORD))
        handle = self.open("CONIN$")
        try:
            for char in text:
                packed = 13 if char == "\r" else user.VkKeyScanW(char)
                code = packed & 255 if packed != -1 else 0
                shift = 16 if packed != -1 and packed & 0x100 else 0
                scan = user.MapVirtualKeyW(code, 0)
                pair = (InputRecord * 2)(
                    InputRecord(1, KeyEvent(True, 1, code, scan, char, shift)),
                    InputRecord(1, KeyEvent(False, 1, code, scan, char, shift)),
                )
                count = W.DWORD()
                if not write(handle, pair, len(pair), C.byref(count)) or count.value != len(pair):
                    raise OSError("가상 콘솔에 키 입력을 전달하지 못했습니다")
                sleep(0.035)
        finally:
            self.close(handle)


def _start(api, console, command, cwd):
    size = C.c_size_t()
    initialize = api.function("InitializeProcThreadAttributeList", W.BOOL, C.c_void_p, W.DWORD,
                              W.DWORD, C.POINTER(C.c_size_t))
    initialize(None, 1, 0, C.byref(size))
    if not size.value:
        raise C.WinError(C.get_last_error())
    attrs = C.create_string_buffer(size.value)
    if not initialize(attrs, 1, 0, C.byref(size)):
        raise C.WinError(C.get_last_error())
    delete = api.function("DeleteProcThreadAttributeList", None, C.c_void_p)
    try:
        update = api.function("UpdateProcThreadAttribute", W.BOOL, C.c_void_p, W.DWORD, C.c_size_t,
                              C.c_void_p, C.c_size_t, C.c_void_p, C.POINTER(C.c_size_t))
        if not update(attrs, 0, 0x00020016, console, C.sizeof(console), None, None):
            raise C.WinError(C.get_last_error())
        startup = StartupInfoEx()
        startup.info.cb = C.sizeof(startup)
        startup.attributes = C.cast(attrs, C.c_void_p)
        process = ProcessInfo()
        create = api.function("CreateProcessW", W.BOOL, W.LPCWSTR, W.LPWSTR, C.c_void_p, C.c_void_p,
                              W.BOOL, W.DWORD, C.c_void_p, W.LPCWSTR, C.POINTER(StartupInfoEx), C.POINTER(ProcessInfo))
        argv = C.create_unicode_buffer(subprocess.list2cmdline(command))
        if not create(command[0], argv, None, None, False, 0x00080000, None, str(cwd),
                      C.byref(startup), C.byref(process)):
            raise C.WinError(C.get_last_error())
        api.close(process.thread)
        return process.process
    finally:
        delete(attrs)


def run_in_pseudoconsole(command, cwd, timeout):
    """Run an interactive program in a console with no attached visible window."""
    api = Console()
    create = api.function("CreatePseudoConsole", W.LONG, Coord, W.HANDLE, W.HANDLE, W.DWORD,
                          C.POINTER(W.HANDLE))
    close = api.function("ClosePseudoConsole", None, W.HANDLE)
    wait = api.function("WaitForSingleObject", W.DWORD, W.HANDLE, W.DWORD)
    terminate = api.function("TerminateProcess", W.BOOL, W.HANDLE, W.UINT)
    get_exit = api.function("GetExitCodeProcess", W.BOOL, W.HANDLE, C.POINTER(W.DWORD))
    with ExitStack() as stack:
        input_read, input_write = api.pipe()
        stack.callback(api.close, input_write)
        with ExitStack() as ends:
            ends.callback(api.close, input_read)
            output_read, output_write = api.pipe()
            stack.callback(api.close, output_read)
            ends.callback(api.close, output_write)

            reader = Thread(target=api.drain, args=(output_read,), daemon=True)
            reader.start()
            stack.callback(reader.join)
            pty = W.HANDLE()
            hr = create(Coord(164, 70), input_read, output_write, 0, C.byref(pty))
            if hr < 0:
                raise OSError(f"Windows 가상 콘솔 생성 실패 (HRESULT {hr:#x})")
            stack.callback(close, pty)
            process = _start(api, pty, command, cwd)
            stack.callback(api.close, process)

        outcome = wait(process, int(timeout * 1000))
        if outcome != 0:
            error = C.get_last_error()
            terminate(process, 1)
            wait(process, 2000)
            if outcome == 258:
                raise subprocess.TimeoutExpired(command, timeout)
            raise C.WinError(error)
        code = W.DWORD()
        if not get_exit(process, C.byref(code)):
            raise C.WinError(C.get_last_error())
        return code.value
