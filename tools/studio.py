"""Run the isolated BiglyBT GUI on a private, never activated Windows desktop."""
from ctypes import (WinDLL, get_last_error, WinError, c_void_p, c_uint32, c_wchar_p,
                    Structure, c_uint16, byref, sizeof, create_unicode_buffer)
from pathlib import Path
import shutil
import subprocess
import sys
import uuid

root = Path(".verification/studio").resolve()
if not (root / "isolated").is_file() or sys.argv[-2] != "Host" or Path(sys.argv[-1]).resolve() != root:
    raise RuntimeError("Use tools/start-host.ps1 -Name studio")
user = WinDLL("user32", use_last_error=True)
user.CreateDesktopW.argtypes = (c_wchar_p, c_void_p, c_void_p, c_uint32, c_uint32, c_void_p)
user.CreateDesktopW.restype = c_void_p
user.CloseDesktop.argtypes = (c_void_p,)


# CPython's STARTUPINFO wrapper omits lpDesktop. Pass the desktop name directly
# and fail the isolated test if Windows cannot create the dedicated process.
class Startup(Structure):
    _fields_ = [("size", c_uint32), ("reserved", c_void_p), ("desktop", c_wchar_p),
                ("title", c_void_p), ("geometry", c_uint32 * 7), ("flags", c_uint32),
                ("show", c_uint16), ("reserved2", c_uint16), ("reserved3", c_void_p),
                ("stdin", c_void_p), ("stdout", c_void_p), ("stderr", c_void_p)]


class Process(Structure):
    _fields_ = [("process", c_void_p), ("thread", c_void_p), ("pid", c_uint32), ("tid", c_uint32)]


kernel = WinDLL("kernel32", use_last_error=True)
kernel.CloseHandle.argtypes = (c_void_p,)
kernel.WaitForSingleObject.argtypes = (c_void_p,c_uint32)
kernel.GetExitCodeProcess.argtypes = (c_void_p,c_void_p)
java = shutil.which("java.exe")
if not java:
    raise SystemExit("Java unavailable")
name = "BiglyBTIntegration" + uuid.uuid4().hex
handle = user.CreateDesktopW(name, None, None, 0, 0x01ff, None)
if not handle:
    raise WinError(get_last_error())
try:
    startup = Startup(size=sizeof(Startup), desktop=name, flags=subprocess.STARTF_USESHOWWINDOW, show=subprocess.SW_HIDE)
    child = Process()
    args = create_unicode_buffer(subprocess.list2cmdline([java, *sys.argv[1:]]))
    if not kernel.CreateProcessW(java, args, None, None, False, subprocess.CREATE_NO_WINDOW,
                                 None, None, byref(startup), byref(child)):
        raise WinError(get_last_error())
    kernel.CloseHandle(child.thread)
    kernel.WaitForSingleObject(child.process, 0xffffffff)
    result = c_uint32()
    kernel.GetExitCodeProcess(child.process, byref(result))
    kernel.CloseHandle(child.process)
    sys.exit(result.value)
finally:
    user.CloseDesktop(handle)
