#!/usr/bin/env python3
"""Give libbox its own gomobile Java runtime namespace.

Xray's AAR embeds go.Seq loading libgojni.so. A second gomobile AAR must use
a distinct Seq class so each native library owns its JNI references.
"""

import pathlib
import sys


root = pathlib.Path(sys.argv[1])


def replace(path: str, old: str, new: str) -> None:
    file = root / path
    source = file.read_text()
    if new in source:
        return
    if old not in source:
        raise SystemExit(f"unexpected gomobile source: {file}: {old!r}")
    file.write_text(source.replace(old, new))


replace("bind/genjava.go", 'if pkg == nil {\n\t\treturn "go"', 'if pkg == nil {\n\t\treturn "boxgo"')
replace("bind/genjava.go", "import go.Seq;", "import boxgo.Seq;")
replace("cmd/gobind/gen.go", 'filepath.Join("java", "go", javaFile)', 'filepath.Join("java", "boxgo", javaFile)')
replace(
    "cmd/gobind/gen.go",
    "func packageDir(path string) (string, error) {\n",
    'func packageDir(path string) (string, error) {\n'
    '\tif root := os.Getenv("GOMOBILE_BOXGO_SOURCE"); root != "" && strings.HasPrefix(path, "github.com/sagernet/gomobile/") {\n'
    '\t\treturn filepath.Join(root, strings.TrimPrefix(path, "github.com/sagernet/gomobile/")), nil\n'
    '\t}\n',
)
replace("bind/java/Seq.java", "package go;", "package boxgo;")
replace("bind/java/Seq.java", "import go.Universe;", "import boxgo.Universe;")
replace("bind/java/seq_android.c.support", "Java_go_Seq_", "Java_boxgo_Seq_")
replace("bind/java/seq_android.c.support", "go/Seq", "boxgo/Seq")
replace("bind/java/context_android.c", "Java_go_Seq_", "Java_boxgo_Seq_")
replace("cmd/gomobile/init.go", "github.com/sagernet/gomobile/cmd/gobind@latest", "github.com/sagernet/gomobile/cmd/gobind@v0.1.12")
