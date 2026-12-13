#!/usr/bin/env python3
"""Strip native libraries for other platforms from the Spring Boot fat jar.

DuckDB, sqlite-jdbc, zstd-jni and JNA each ship natives for many OS/CPU pairs. The macOS app only runs on
Apple Silicon, so everything else is dead weight (about 60 MB). This rewrites the nested jars under
BOOT-INF/lib/ keeping only the natives for one platform. Nested jars stay STORED, as Spring Boot requires.

    scripts/slim_jar.py target/tokenpulse.jar                         # macos-arm64, rewrite in place
    scripts/slim_jar.py target/tokenpulse.jar -o out.jar --platform linux-amd64
"""
import argparse
import io
import os
import re
import sys
import tempfile
import zipfile

# library jar prefix -> (regex that marks an entry as a native for some platform, keep-prefix per platform)
LIBRARIES = {
    "duckdb_jdbc-": (re.compile(r"^libduckdb_java\.so_"), {
        "macos-arm64": "libduckdb_java.so_macos_arm64",
        "linux-amd64": "libduckdb_java.so_linux_amd64",
        "linux-arm64": "libduckdb_java.so_linux_arm64",
    }),
    "sqlite-jdbc-": (re.compile(r"^org/sqlite/native/[^/]+/[^/]+/"), {
        "macos-arm64": "org/sqlite/native/Mac/aarch64/",
        "linux-amd64": "org/sqlite/native/Linux/x86_64/",
        "linux-arm64": "org/sqlite/native/Linux/aarch64/",
    }),
    "zstd-jni-": (re.compile(r"^(aix|darwin|freebsd|linux|win)/[^/]+/"), {
        "macos-arm64": "darwin/aarch64/",
        "linux-amd64": "linux/amd64/",
        "linux-arm64": "linux/aarch64/",
    }),
    # JNA natives live in com/sun/jna/<os>-<arch>/; Java packages there (ptr, win32, internal) have no dash.
    "jna-": (re.compile(r"^com/sun/jna/[a-z0-9]+-[a-z0-9-]+/"), {
        "macos-arm64": "com/sun/jna/darwin-aarch64/",
        "linux-amd64": "com/sun/jna/linux-x86-64/",
        "linux-arm64": "com/sun/jna/linux-aarch64/",
    }),
}
PLATFORMS = sorted({p for _, keep in LIBRARIES.values() for p in keep})


def library_for(name):
    base = os.path.basename(name)
    if not (name.startswith("BOOT-INF/lib/") and base.endswith(".jar")):
        return None
    for prefix, rule in LIBRARIES.items():
        if base.startswith(prefix):
            return rule
    return None


def slim_nested(data, rule, platform):
    native, keep = rule
    keep_prefix = keep[platform]
    src = zipfile.ZipFile(io.BytesIO(data))
    out = io.BytesIO()
    dropped = 0
    with zipfile.ZipFile(out, "w") as dst:
        for info in src.infolist():
            if native.match(info.filename) and not info.filename.startswith(keep_prefix):
                dropped += 1
                continue
            dst.writestr(info, src.read(info), compress_type=info.compress_type)
    if dropped == 0:
        raise SystemExit(f"no natives dropped: layout of this library changed, update slim_jar.py")
    if not any(n.startswith(keep_prefix) for n in src.namelist()):
        raise SystemExit(f"{keep_prefix} not found: this library has no {platform} native")
    return out.getvalue(), dropped


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("jar")
    ap.add_argument("-o", "--output", help="output jar (default: rewrite in place)")
    ap.add_argument("--platform", default="macos-arm64", choices=PLATFORMS)
    args = ap.parse_args()

    output = args.output or args.jar
    before = os.path.getsize(args.jar)
    fd, tmp = tempfile.mkstemp(suffix=".jar", dir=os.path.dirname(os.path.abspath(output)))
    os.close(fd)
    try:
        with zipfile.ZipFile(args.jar) as src, zipfile.ZipFile(tmp, "w") as dst:
            for info in src.infolist():
                data = src.read(info)
                rule = library_for(info.filename)
                if rule is not None:
                    data, dropped = slim_nested(data, rule, args.platform)
                    print(f"  {os.path.basename(info.filename)}: dropped {dropped} natives")
                    info.compress_type = zipfile.ZIP_STORED
                dst.writestr(info, data, compress_type=info.compress_type)
        os.replace(tmp, output)
    except BaseException:
        os.unlink(tmp)
        raise
    after = os.path.getsize(output)
    print(f"  {before / 1e6:.1f} MB -> {after / 1e6:.1f} MB ({args.platform})")


if __name__ == "__main__":
    sys.exit(main())
