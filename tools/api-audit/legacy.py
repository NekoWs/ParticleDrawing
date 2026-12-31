"""Freeze one old consumer JAR, then check it on another exported Gradle classpath."""

import argparse
import hashlib
import os
from pathlib import Path
import subprocess

from scan import compiler_classpath

HERE = Path(__file__).parent


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("operation", choices=["freeze", "check"])
    parser.add_argument("classpath", type=Path)
    parser.add_argument("consumer", type=Path)
    args = parser.parse_args()
    jdk = Path(os.environ["JAVA_HOME"]) / "bin"
    cp = os.pathsep.join(p for p in args.classpath.read_text(encoding="utf8").strip().split(os.pathsep)
                         if p and Path(p).exists())
    if args.operation == "freeze":
        if args.consumer.exists():
            parser.error("Choose a new path. The original consumer must remain unchanged.")
        args.consumer.parent.mkdir(parents=True, exist_ok=True)
        classes = args.consumer.with_name(args.consumer.name + ".classes")
        classes.mkdir()
        output = str(classes)
        subprocess.run([jdk / "java", "-cp", compiler_classpath(), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
                        "-no-stdlib", "-no-reflect", "-jvm-target", "21", "-cp", cp, "-d", output,
                        HERE / "legacy/Before.kt"], check=True)
        subprocess.run([jdk / "javac", "-encoding", "UTF-8", "-proc:none", "-cp", cp + os.pathsep + output,
                        "-d", output, HERE / "legacy/Before.java"], check=True)
        subprocess.run([jdk / "jar", "cf", args.consumer, "-C", output, "."], check=True)
    print(hashlib.sha256(args.consumer.read_bytes()).hexdigest(), args.consumer, flush=True)
    subprocess.run([jdk / "java", "-cp", str(args.consumer) + os.pathsep + cp, "frozen.Before"], check=True)


if __name__ == "__main__":
    main()
