#!/usr/bin/env python3
"""Fix stringResource() calls inside non-@Composable .semantics {} blocks.

Replaces stringResource(...) with context.getString(...) inside every
.semantics { } block, and inserts `val context = LocalContext.current`
at the top of each enclosing @Composable function (plus the import).
Run on one file or a directory; prints what it changed. Idempotent.
"""
import re
import sys
from pathlib import Path


def find_semantics_spans(text):
    """Return list of (start_idx, end_idx) for `.semantics { ... }` blocks."""
    spans = []
    for m in re.finditer(r"\.semantics\s*\{", text):
        start = m.end() - 1  # the '{'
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
    """Find the @Composable fun whose body contains line_no (0-based).

    Returns the 0-based index of the line holding the body's opening '{',
    or None.
    """
    # scan upward for '@Composable' then the 'fun' line
    i = line_no
    fun_line = None
    while i >= 0:
        if re.match(r"\s*fun\s+\w+\s*\(", lines[i]):
            # check @Composable within the 3 lines above (annotations)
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
    # find the body-opening '{': scan forward tracking paren depth;
    # the first '{' at paren depth 0 opens the body.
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
    changed_sites = []
    for (s, e) in spans:
        block = text[s:e]
        if "stringResource(" in block:
            changed_sites.append((s, e))
    if not changed_sites:
        return False
    # replace stringResource( -> context.getString( inside the spans
    # (do it right-to-left so offsets stay valid)
    for (s, e) in reversed(changed_sites):
        text = text[:s] + text[s:e].replace("stringResource(", "context.getString(") + text[e:]
    lines = text.split("\n")
    # figure out which functions need `val context`
    body_braces = set()
    for (s, e) in changed_sites:
        line_no = text[:s].count("\n")
        brace_line = enclosing_composable_fn(lines, line_no)
        if brace_line is not None:
            body_braces.add(brace_line)
    # insert `val context = LocalContext.current` after each body brace
    # (right-to-left), skipping functions that already have one
    for brace_line in sorted(body_braces, reverse=True):
        # find the end of this function body to check for an existing val
        body_text = "\n".join(lines[brace_line:brace_line + 200])
        # crude: check the next 5 lines for an existing context val
        window = "\n".join(lines[brace_line:brace_line + 6])
        if "val context = LocalContext.current" in window:
            continue
        indent = "    "
        lines.insert(brace_line + 1, indent + "val context = LocalContext.current")
    text = "\n".join(lines)
    if "import androidx.compose.ui.platform.LocalContext" not in text:
        # insert after the last import
        ls = text.split("\n")
        idx = -1
        for i, l in enumerate(ls):
            if l.startswith("import "):
                idx = i
        ls.insert(idx + 1, "import androidx.compose.ui.platform.LocalContext")
        text = "\n".join(ls)
    Path(path).write_text(text)
    return True


if __name__ == "__main__":
    for target in sys.argv[1:]:
        p = Path(target)
        files = [p] if p.is_file() else sorted(p.rglob("*.kt"))
        for f in files:
            if fix_file(str(f)):
                print("fixed:", f)
