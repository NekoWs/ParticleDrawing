"""Launch a process tree on a Windows desktop that is never made active."""

import ctypes as ct
from contextlib import contextmanager
from ctypes import wintypes as wt
import msvcrt
import os
import time
import uuid


class StartupInfo(ct.Structure):
    _fields_ = [
        ("cb", wt.DWORD), ("reserved", wt.LPWSTR), ("desktop", wt.LPWSTR), ("title", wt.LPWSTR),
        ("x", wt.DWORD), ("y", wt.DWORD), ("width", wt.DWORD), ("height", wt.DWORD),
        ("columns", wt.DWORD), ("rows", wt.DWORD), ("fill", wt.DWORD), ("flags", wt.DWORD),
        ("show", wt.WORD), ("reserved_size", wt.WORD), ("reserved_bytes", ct.c_void_p),
        ("stdin", wt.HANDLE), ("stdout", wt.HANDLE), ("stderr", wt.HANDLE),
    ]


class ProcessInfo(ct.Structure):
    _fields_ = [
        ("process", wt.HANDLE), ("thread", wt.HANDLE), ("pid", wt.DWORD), ("tid", wt.DWORD),
    ]


class StartupInfoEx(ct.Structure):
    _fields_ = [("info", StartupInfo), ("attributes", ct.c_void_p)]


class JobBasicLimits(ct.Structure):
    _fields_ = [
        ("per_process_time", ct.c_int64), ("per_job_time", ct.c_int64), ("flags", wt.DWORD),
        ("min_working_set", ct.c_size_t), ("max_working_set", ct.c_size_t), ("max_processes", wt.DWORD),
        ("affinity", ct.c_size_t), ("priority", wt.DWORD), ("scheduling_class", wt.DWORD),
    ]


class JobExtendedLimits(ct.Structure):
    _fields_ = [
        ("basic", JobBasicLimits), ("io_counters", ct.c_uint64 * 6),
        ("process_memory", ct.c_size_t), ("job_memory", ct.c_size_t),
        ("peak_process_memory", ct.c_size_t), ("peak_job_memory", ct.c_size_t),
    ]


class JobAccounting(ct.Structure):
    _fields_ = [
        ("total_user_time", ct.c_int64), ("total_kernel_time", ct.c_int64),
        ("period_user_time", ct.c_int64), ("period_kernel_time", ct.c_int64),
        ("page_faults", wt.DWORD), ("total_processes", wt.DWORD),
        ("active_processes", wt.DWORD), ("terminated_processes", wt.DWORD),
    ]


def bind(library, name, result, *arguments):
    function = getattr(library, name)
    function.restype = result
    function.argtypes = arguments
    return function


kernel = ct.WinDLL("kernel32", use_last_error=True)
user = ct.WinDLL("user32", use_last_error=True)
create_desktop = bind(user, "CreateDesktopW", wt.HANDLE, wt.LPCWSTR, wt.LPCWSTR, ct.c_void_p,
                      wt.DWORD, wt.DWORD, ct.c_void_p)
close_desktop = bind(user, "CloseDesktop", wt.BOOL, wt.HANDLE)
create_job = bind(kernel, "CreateJobObjectW", wt.HANDLE, ct.c_void_p, wt.LPCWSTR)
create_process = bind(kernel, "CreateProcessW", wt.BOOL, wt.LPCWSTR, wt.LPWSTR,
                      ct.c_void_p, ct.c_void_p, wt.BOOL, wt.DWORD, ct.c_void_p, wt.LPCWSTR,
                      ct.POINTER(StartupInfoEx), ct.POINTER(ProcessInfo))
init_attributes = bind(kernel, "InitializeProcThreadAttributeList", wt.BOOL, ct.c_void_p, wt.DWORD,
                       wt.DWORD, ct.POINTER(ct.c_size_t))
update_attribute = bind(kernel, "UpdateProcThreadAttribute", wt.BOOL, ct.c_void_p, wt.DWORD, ct.c_size_t,
                        ct.c_void_p, ct.c_size_t, ct.c_void_p, ct.c_void_p)
delete_attributes = bind(kernel, "DeleteProcThreadAttributeList", None, ct.c_void_p)
set_job_limits = bind(kernel, "SetInformationJobObject", wt.BOOL, wt.HANDLE, ct.c_int,
                      ct.POINTER(JobExtendedLimits), wt.DWORD)
query_job = bind(kernel, "QueryInformationJobObject", wt.BOOL, wt.HANDLE, ct.c_int,
                 ct.POINTER(JobAccounting), wt.DWORD, ct.c_void_p)
terminate_job = bind(kernel, "TerminateJobObject", wt.BOOL, wt.HANDLE, wt.UINT)
wait = bind(kernel, "WaitForSingleObject", wt.DWORD, wt.HANDLE, wt.DWORD)
get_exit_code = bind(kernel, "GetExitCodeProcess", wt.BOOL, wt.HANDLE, ct.POINTER(wt.DWORD))
close = bind(kernel, "CloseHandle", wt.BOOL, wt.HANDLE)

CREATE_UNICODE_ENVIRONMENT = 0x400
CREATE_NO_WINDOW = 0x08000000
EXTENDED_STARTUPINFO_PRESENT = 0x00080000
STARTF_USESTDHANDLES = 0x100
DESKTOP_ACCESS = 0x01FF
JOB_BASIC_ACCOUNTING_INFORMATION = 1
JOB_EXTENDED_LIMIT_INFORMATION = 9
JOB_LIMIT_KILL_ON_CLOSE = 0x2000
PROC_THREAD_ATTRIBUTE_HANDLE_LIST = 0x00020002
PROC_THREAD_ATTRIBUTE_JOB_LIST = 0x0002000D


def checked(value):
    if not value:
        raise ct.WinError(ct.get_last_error())
    return value


class Process:
    def __init__(self, handle):
        self.handle = handle

    def poll(self):
        wait_result = wait(self.handle, 0)
        if wait_result == 258:
            return None
        if wait_result != 0:
            raise ct.WinError(ct.get_last_error())
        status = wt.DWORD()
        checked(get_exit_code(self.handle, ct.byref(status)))
        return status.value


def stop_job(job):
    checked(terminate_job(job, 1))
    info = JobAccounting()
    deadline = time.monotonic() + 10
    while True:
        checked(query_job(job, JOB_BASIC_ACCOUNTING_INFORMATION, ct.byref(info), ct.sizeof(info), None))
        if not info.active_processes:
            return
        if time.monotonic() >= deadline:
            raise TimeoutError(f"Hidden desktop still has {info.active_processes} active processes")
        time.sleep(0.05)


@contextmanager
def launch_attributes(job, stdin, stdout):
    size = ct.c_size_t()
    init_attributes(None, 2, 0, ct.byref(size))
    attributes = ct.create_string_buffer(size.value)
    checked(init_attributes(attributes, 2, 0, ct.byref(size)))
    jobs = (wt.HANDLE * 1)(job)
    handles = (wt.HANDLE * 2)(stdin, stdout)
    try:
        checked(update_attribute(attributes, 0, PROC_THREAD_ATTRIBUTE_JOB_LIST, jobs, ct.sizeof(jobs), None, None))
        checked(update_attribute(attributes, 0, PROC_THREAD_ATTRIBUTE_HANDLE_LIST, handles, ct.sizeof(handles), None, None))
        yield ct.cast(attributes, ct.c_void_p)
    finally:
        delete_attributes(attributes)


@contextmanager
def launch(executable, commandline, cwd, environment, log):
    desktop_name = f"PDRecording-{uuid.uuid4().hex}"
    desktop = checked(create_desktop(desktop_name, None, None, 0, DESKTOP_ACCESS, None))
    process = ProcessInfo()
    job = None
    try:
        job = checked(create_job(None, None))
        limits = JobExtendedLimits()
        limits.basic.flags = JOB_LIMIT_KILL_ON_CLOSE
        checked(set_job_limits(job, JOB_EXTENDED_LIMIT_INFORMATION, ct.byref(limits), ct.sizeof(limits)))
        startup = StartupInfoEx()
        startup.info.cb = ct.sizeof(startup)
        startup.info.desktop = desktop_name
        startup.info.flags = STARTF_USESTDHANDLES
        # Gradle must not hand the client off to a daemon outside this job.
        # ClipCursor is shared across desktops. Mark this process tree so the
        # game never requests pointer capture, including direct JAR launches.
        environment = {k: v for k, v in environment.items() if k.upper() != "PD_HIDDEN_DESKTOP"}
        environment["PD_HIDDEN_DESKTOP"] = "1"
        gradle_opts = next((key for key in environment if key.upper() == "GRADLE_OPTS"), "GRADLE_OPTS")
        environment[gradle_opts] = (environment.get(gradle_opts, "") + " -Dorg.gradle.daemon=false").strip()
        env = ct.create_unicode_buffer("\0".join(
            f"{key}={value}" for key, value in sorted(environment.items(), key=lambda item: item[0].upper())
        ) + "\0")
        with open(os.devnull, "rb") as input_stream, log.open("wb") as output_stream:
            startup.info.stdin = msvcrt.get_osfhandle(input_stream.fileno())
            startup.info.stdout = startup.info.stderr = msvcrt.get_osfhandle(output_stream.fileno())
            os.set_handle_inheritable(startup.info.stdin, True)
            os.set_handle_inheritable(startup.info.stdout, True)
            # The process starts inside the job even if the owner is terminated during creation.
            with launch_attributes(job, startup.info.stdin, startup.info.stdout) as attributes:
                startup.attributes = attributes
                checked(create_process(executable, ct.create_unicode_buffer(commandline), None, None, True,
                                       EXTENDED_STARTUPINFO_PRESENT | CREATE_UNICODE_ENVIRONMENT | CREATE_NO_WINDOW,
                                       env, str(cwd), ct.byref(startup), ct.byref(process)))
        yield Process(process.process)
    finally:
        try:
            if process.process:
                stop_job(job)
                result = wait(process.process, 10000)
                if result == 258:
                    raise TimeoutError("Hidden desktop launcher did not exit")
                if result != 0:
                    raise ct.WinError(ct.get_last_error())
        finally:
            if job:
                close(job)
            if process.process:
                close(process.process)
                close(process.thread)
            close_desktop(desktop)
