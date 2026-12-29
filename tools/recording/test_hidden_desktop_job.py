import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import unittest

if os.name == "nt":
    from ctypes import wintypes as wt
    from hidden_desktop import bind, checked, close, kernel, launch, wait

    open_process = bind(kernel, "OpenProcess", wt.HANDLE, wt.DWORD, wt.BOOL, wt.DWORD)


CHILD = "import time; time.sleep(60)"
PARENT = """
import os, pathlib, subprocess, sys, time
child = subprocess.Popen([sys.executable, '-c', sys.argv[1]],
                         stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
pathlib.Path(sys.argv[2]).write_text(f'{os.getpid()} {child.pid}')
release = pathlib.Path(sys.argv[3])
while not release.exists():
    time.sleep(0.05)
"""
CONTROLLER = """
import os, pathlib, subprocess, sys, time
from hidden_desktop import launch
root, log, *command = sys.argv[1:]
with launch(command[0], subprocess.list2cmdline(command), pathlib.Path(root), os.environ, pathlib.Path(log)):
    time.sleep(60)
"""


@unittest.skipUnless(os.name == "nt", "Windows job objects")
class HiddenDesktopJobTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.pid_path = self.root / "pid"
        self.release = self.root / "release"
        self.log = self.root / "out.log"
        self.command = [sys.executable, "-c", PARENT, CHILD, str(self.pid_path), str(self.release)]

    def wait_for_processes(self):
        deadline = time.monotonic() + 10
        while time.monotonic() < deadline:
            try:
                parent_pid, child_pid = map(int, self.pid_path.read_text().split())
            except (FileNotFoundError, ValueError):
                time.sleep(0.05)
                continue
            handles = []
            for pid in (parent_pid, child_pid):
                handle = checked(open_process(0x00100000, False, pid))
                self.addCleanup(close, handle)
                self.assertEqual(258, wait(handle, 0), "process was already stopped")
                handles.append(handle)
            return handles
        self.fail("launcher did not start its child")

    def launch_parent(self):
        return launch(sys.executable, subprocess.list2cmdline(self.command), self.root, os.environ, self.log)

    def test_only_hidden_descendants_receive_mouse_guard(self):
        previous = os.environ.get("PD_HIDDEN_DESKTOP")
        command = [sys.executable, "-c", "import os; print(os.environ['PD_HIDDEN_DESKTOP'])"]
        with launch(sys.executable, subprocess.list2cmdline(command), self.root, os.environ, self.log) as child:
            deadline = time.monotonic() + 10
            while child.poll() is None and time.monotonic() < deadline:
                time.sleep(0.05)
            self.assertEqual(0, child.poll())
        self.assertEqual("1", self.log.read_text().strip())
        self.assertEqual(previous, os.environ.get("PD_HIDDEN_DESKTOP"))

    def test_parent_can_exit_before_its_child(self):
        with self.launch_parent() as parent:
            processes = self.wait_for_processes()
            self.release.touch()
            deadline = time.monotonic() + 10
            while parent.poll() is None and time.monotonic() < deadline:
                time.sleep(0.05)
            self.assertEqual(0, parent.poll())
        self.assert_processes_stopped(processes)

    def test_timeout_closes_the_job(self):
        with self.assertRaises(TimeoutError), self.launch_parent():
            processes = self.wait_for_processes()
            raise TimeoutError("test deadline")
        self.assert_processes_stopped(processes)

    def test_forced_controller_exit_closes_the_job(self):
        controller = subprocess.Popen(
            [sys.executable, "-c", CONTROLLER, str(self.root), str(self.log), *self.command],
            cwd=Path(__file__).resolve().parent, creationflags=subprocess.CREATE_NO_WINDOW,
        )
        try:
            processes = self.wait_for_processes()
        finally:
            controller.kill()
            controller.wait(timeout=10)
        self.assert_processes_stopped(processes)

    def assert_processes_stopped(self, processes):
        for process in processes:
            self.assertEqual(0, wait(process, 10000))
