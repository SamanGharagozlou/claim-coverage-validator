"""Run the fixed Java trial using packaged dependencies, without an application server."""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--follow-up", action="store_true", help="select the second set of six synthetic cases")
    parser.add_argument("--live", action="store_true", help="prompt after offline checks for up to six paid requests")
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[1]
    jars = list((root / "target").glob("claim-coverage-validator-*.jar"))
    tests = root / "target/test-classes"
    if len(jars) != 1 or not tests.is_dir():
        parser.error("Run ./mvnw -B clean verify first")
    env = {k: v for k, v in os.environ.items()
           if k not in {"ANTHROPIC_API_KEY", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS"}}
    with tempfile.TemporaryDirectory() as temp, zipfile.ZipFile(jars[0]) as package:
        for entry in package.namelist():
            if entry.startswith("BOOT-INF/lib/") and entry.endswith(".jar"):
                with package.open(entry) as src, (Path(temp) / Path(entry).name).open("xb") as dst:
                    shutil.copyfileobj(src, dst)
        cp = os.pathsep.join(map(str, [root / "target/classes", tests, Path(temp) / "*"]))
        command = ["java", "-cp", cp, "io.github.samangharagozlou.claimcoverage.NarrativeTrial"]
        if args.follow_up:
            command.append("--follow-up")
        if args.live:
            command.append("--live")
        raise SystemExit(subprocess.run(command, cwd=root, env=env).returncode)


if __name__ == "__main__":
    main()
