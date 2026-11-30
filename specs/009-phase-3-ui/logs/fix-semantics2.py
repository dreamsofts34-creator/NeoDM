#!/usr/bin/env python3
"""Fix-up: ensure every .semantics { context.getString(...) } site has a
`val context = LocalContext.current` in its IMMEDIATELY enclosing
@Composable function (the first pass missed `private fun` helpers because
its regex required `fun` at line start). Idempotent.
"""
import re
import sys
from pathlib import Path


def find_semantics_spans(text):
    spans = []
    for m in re.finditer(r"\.semantics\s*\{", text):
        start = m.end() - 1
        depth = 0
        i = start
        in_str = None
        while i < len(text):
            c = text[i]
            if in_str:
                if c == "\\":
                    i += 2
                    continue
                if c == in_str:
                    in_str = None
            else:
                if c in ("\"", "'"):
                    in_str = c
                elif c == "{":
                    depth += 1
                elif c == "}":
                    depth -= 1
                    if depth == 0:
                        spans.append((m.start(), i + 1))
                        break
            i += 1
    return spans


def enclosing_composable_fn(lines, line_no):
    i = line_no
    fun_line = None
    while i >= 0:
        if re.match(r"\s*(?:private|public|internal|protected)?\s*fun\s+\w+\s*\(", lines[i]):
            j = i - 1
            seen = False
            while j >= max(0, i - 4):
                if "@Composable" in lines[j]:
                    seen = True
                    break
                j -= 1
            if seen:
                fun_line = i
                break
        i -= 1
    if fun_line is None:
        return None
    depth = 0
    for k in range(fun_line, min(len(lines), fun_line + 40)):
        for ch in lines[k]:
            if ch == "(":
                depth += 1
            elif ch == ")":
                depth -= 1
            elif ch == "{" and depth == 0:
                return k
    return None


def fix_file(path):
    text = Path(path).read_text()
    lines = text.split("\n")
    spans = find_semantics_spans(text)
    need = set()
    for (s, e) in spans:
        if "context.getString(" in text[s:e]:
            line_no = text[:s].count("\n")
            brace_line = enclosing_composable_fn(lines, line_no)
            if brace_line is not None:
                need.add(brace_line)
    inserted = 0
    for brace_line in sorted(need, reverse=True):
        window = "\n".join(lines[brace_line:brace_line + 6])
        if "val context = LocalContext.current" in window:
            continue
        lines.insert(brace_line + 1, "    val context = LocalContext.current")
        inserted += 1
    if inserted:
        Path(path).write_text("\n".join(lines))
        print("fixed:", path, "inserted", inserted)
        return True
    return False


if __name__ == "__main__":
    for target in sys.argv[1:]:
        p = Path(target)
        files = [p] if p.is_file() else sorted(p.rglob("*.kt"))
        for f in files:
            fix_file(str(f))
