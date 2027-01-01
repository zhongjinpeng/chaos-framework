#!/usr/bin/env python3
"""Rewrite renamed or removed chaos configuration keys to the current layout.

Reads the same rename table the framework uses for its startup check
(chaos-autoconfigure/src/main/resources/META-INF/chaos/renamed-properties.properties)
and rewrites application*.yml / *.yaml / *.properties files in place.

Usage:
    scripts/migrate-config.py [--dry-run] [--mapping FILE] PATH [PATH ...]

PATH may be a file or a directory (searched recursively for application*.yml,
application*.yaml, application*.properties and bootstrap*.*).

Supported rule kinds (see the header of the mapping file):
    new.key                 rename, value kept (sub-keys such as list indexes or map entries move along)
    -note                   removed, the key is dropped and the note printed
    new.key#quota-limit     limit/window pairs merged into one "<limit>/<window>" value
    new.key#quota-window
    list.key[+item]         item appended to list.key when the old value is true

Only block-style YAML is restructured (the style Spring Boot configs use). Comments
attached to moved keys travel with them; values are copied verbatim.
"""

from __future__ import annotations

import argparse
import os
import re
import sys
from dataclasses import dataclass, field
from pathlib import Path

DEFAULT_MAPPING = (
    Path(__file__).resolve().parent.parent
    / "chaos-autoconfigure/src/main/resources/META-INF/chaos/renamed-properties.properties"
)

# Original defaults of the authorization rate-limit quotas, used when only one half of a pair is configured.
QUOTA_DEFAULTS = {
    "chaos.authorization.rate-limit.sms-send.per-ip": ("10", "1m"),
    "chaos.authorization.rate-limit.sms-send.per-mobile": ("10", "1h"),
    "chaos.authorization.rate-limit.sms-send.global": ("1000", "1m"),
    "chaos.authorization.rate-limit.login.per-ip": ("60", "1m"),
    "chaos.authorization.rate-limit.login.global": ("0", "1m"),
    "chaos.authorization.rate-limit.captcha.per-ip": ("30", "1m"),
    "chaos.authorization.rate-limit.captcha.global": ("0", "1m"),
}

CONFIG_FILE = re.compile(r"^(application|bootstrap)[-\w.]*\.(ya?ml|properties)$")


# --------------------------------------------------------------------------- rules


@dataclass(frozen=True)
class Rule:
    old: str
    kind: str  # rename | remove | quota-limit | quota-window | append
    target: str = ""
    note: str = ""
    item: str = ""


def normalize(key: str) -> str:
    """Spring relaxed-binding form: lower case, no dashes/underscores, keep dots and [index]."""
    key = key.strip().strip("'\"")
    return re.sub(r"[-_]", "", key).lower()


def split_key(key: str) -> list[str]:
    parts: list[str] = []
    for chunk in re.findall(r"\[[^\]]*\]|[^.\[\]]+", key):
        parts.append(chunk)
    return parts


def load_rules(path: Path) -> list[Rule]:
    rules: list[Rule] = []
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or "=" not in line:
            continue
        old, value = (part.strip() for part in line.split("=", 1))
        if value.startswith("-"):
            rules.append(Rule(old, "remove", note=value[1:].strip()))
        elif value.endswith("#quota-limit"):
            rules.append(Rule(old, "quota-limit", value[: -len("#quota-limit")]))
        elif value.endswith("#quota-window"):
            rules.append(Rule(old, "quota-window", value[: -len("#quota-window")]))
        elif re.search(r"\[\+[^\]]+\]$", value):
            target, item = re.match(r"^(.*)\[\+([^\]]+)\]$", value).groups()
            rules.append(Rule(old, "append", target, item=item))
        else:
            rules.append(Rule(old, "rename", value))
    return rules


class RuleSet:
    def __init__(self, rules: list[Rule]):
        self.rules = rules
        self.by_name = {normalize(r.old): r for r in rules}

    def exact(self, key: str) -> Rule | None:
        return self.by_name.get(normalize(key))

    def longest_prefix(self, key: str) -> tuple[Rule, str] | None:
        """Rule whose old key equals ``key`` or is an ancestor of it; returns (rule, suffix)."""
        parts = split_key(key)
        for size in range(len(parts), 0, -1):
            candidate = join_key(parts[:size])
            rule = self.exact(candidate)
            if rule is not None:
                return rule, join_key(parts[size:], leading=True)
        return None


def join_key(parts: list[str], leading: bool = False) -> str:
    out = ""
    for part in parts:
        if part.startswith("["):
            out += part
        elif out or leading:
            out += "." + part
        else:
            out += part
    return out


# --------------------------------------------------------------------------- report


@dataclass
class Report:
    changes: list[str] = field(default_factory=list)
    warnings: list[str] = field(default_factory=list)

    def change(self, msg: str) -> None:
        self.changes.append(msg)

    def warn(self, msg: str) -> None:
        self.warnings.append(msg)


def strip_comment(value: str) -> str:
    out, quote = [], None
    for i, ch in enumerate(value):
        if quote:
            if ch == quote:
                quote = None
        elif ch in "'\"":
            quote = ch
        elif ch == "#" and (i == 0 or value[i - 1] in " \t"):
            break
        out.append(ch)
    return "".join(out).strip()


def unquote(value: str) -> str:
    value = value.strip()
    if len(value) >= 2 and value[0] == value[-1] and value[0] in "'\"":
        return value[1:-1]
    return value


def is_true(value: str) -> bool:
    return unquote(strip_comment(value)).lower() == "true"


def quota_value(target: str, limit: str | None, window: str | None) -> str:
    default_limit, default_window = QUOTA_DEFAULTS.get(target, ("0", "1m"))
    limit = unquote(limit) if limit is not None else default_limit
    window = unquote(window) if window is not None else default_window
    if limit.strip() in ("", "0") or limit.strip().startswith("-"):
        return "0"
    if re.fullmatch(r"\d+", window.strip()):
        window = window.strip() + "ms"
    return f"{limit.strip()}/{window.strip()}"


# --------------------------------------------------------------------------- properties


PROPERTY_LINE = re.compile(r"^(\s*)([^#!\s][^=:\s]*)(\s*[=:]\s*)(.*)$")


def migrate_properties(text: str, rules: RuleSet, report: Report) -> str:
    lines = text.splitlines()
    out: list[str] = []
    quotas: dict[str, dict[str, str]] = {}
    quota_line: dict[str, int] = {}
    appends: dict[str, list[str]] = {}
    append_line: dict[str, int] = {}
    present: dict[str, int] = {}
    for line in lines:
        match = PROPERTY_LINE.match(line)
        if not match or line.lstrip().startswith(("#", "!")):
            out.append(line)
            continue
        indent, key, sep, value = match.groups()
        found = rules.longest_prefix(key)
        if found is None:
            present[normalize(key)] = len(out)
            out.append(line)
            continue
        rule, suffix = found
        if rule.kind == "rename":
            new_key = rule.target + suffix
            if normalize(new_key) in present:
                report.warn(f"{key}: {new_key} already set, old value dropped")
                continue
            report.change(f"{key} -> {new_key}")
            present[normalize(new_key)] = len(out)
            out.append(f"{indent}{new_key}{sep}{value}")
        elif rule.kind == "remove":
            report.warn(f"{key}: removed ({rule.note})")
        elif rule.kind in ("quota-limit", "quota-window"):
            slot = quotas.setdefault(rule.target, {})
            slot["limit" if rule.kind == "quota-limit" else "window"] = strip_comment(value)
            if rule.target not in quota_line:
                quota_line[rule.target] = len(out)
                out.append(None)  # placeholder
            report.change(f"{key} -> {rule.target}")
        elif rule.kind == "append":
            report.change(f"{key} -> {rule.target} (+{rule.item})" if is_true(value) else f"{key}: removed (false)")
            if is_true(value):
                appends.setdefault(rule.target, []).append(rule.item)
                if rule.target not in append_line:
                    append_line[rule.target] = len(out)
                    out.append(None)
    for target, slot in quotas.items():
        out[quota_line[target]] = f"{target}={quota_value(target, slot.get('limit'), slot.get('window'))}"
    for target, items in appends.items():
        existing = present.get(normalize(target))
        if existing is not None and out[existing] is not None:
            m = PROPERTY_LINE.match(out[existing])
            merged = [v.strip() for v in m.group(4).split(",") if v.strip()]
            merged += [i for i in items if i not in merged]
            out[existing] = f"{m.group(1)}{m.group(2)}{m.group(3)}{','.join(merged)}"
            out[append_line[target]] = None
        else:
            out[append_line[target]] = f"{target}={','.join(items)}"
    result = "\n".join(line for line in out if line is not None)
    return result + ("\n" if text.endswith("\n") else "")


# --------------------------------------------------------------------------- yaml


KEY_LINE = re.compile(r"^(\s*)((?:\"[^\"]*\"|'[^']*'|\[[^\]]*\]|[^\s#'\"\-\[][^:#]*?|-[^\s][^:#]*?))\s*:(?:\s+(.*)|\s*)$")


@dataclass
class Node:
    key: str
    indent: int
    value: str  # inline value text after "key:" (may contain comment)
    leading: list[str] = field(default_factory=list)  # comment / blank lines before the key
    body: list[str] = field(default_factory=list)  # raw lines (list items, block scalars) under the key
    children: list["Node"] = field(default_factory=list)
    parent: "Node | None" = None

    def path(self) -> str:
        names: list[str] = []
        node: Node | None = self
        while node is not None and node.parent is not None:
            names.append(unquote(node.key))
            node = node.parent
        return ".".join(reversed(names))

    def is_leaf(self) -> bool:
        return not self.children


def parse_yaml_document(lines: list[str]) -> tuple[Node, list[str]]:
    root = Node("", -1, "")
    stack = [root]
    pending: list[str] = []
    raw_owner: Node | None = None
    raw_indent = -1
    for line in lines:
        stripped = line.strip()
        indent = len(line) - len(line.lstrip(" "))
        if raw_owner is not None:
            if stripped == "" or indent > raw_indent or (stripped.startswith("- ") or stripped == "-") and indent >= raw_indent:
                if stripped == "" or stripped.startswith("#"):
                    pending.append(line)
                else:
                    raw_owner.body.extend(pending)
                    pending = []
                    raw_owner.body.append(line)
                continue
            raw_owner = None
        if stripped == "" or stripped.startswith("#"):
            pending.append(line)
            continue
        match = KEY_LINE.match(line)
        if match is None or stripped.startswith("- ") or stripped == "-":
            while len(stack) > 1 and stack[-1].indent >= indent:
                stack.pop()
            owner = stack[-1]
            owner.body.extend(pending)
            pending = []
            owner.body.append(line)
            raw_owner, raw_indent = owner, owner.indent if stripped.startswith("-") else indent - 1
            if stripped.startswith("-"):
                raw_indent = indent
            continue
        key, value = match.group(2).strip(), (match.group(3) or "")
        while stack[-1].indent >= indent:
            stack.pop()
        parent = stack[-1]
        node = Node(key, indent, value, leading=pending, parent=parent)
        pending = []
        parent.children.append(node)
        stack.append(node)
        bare = strip_comment(value)
        if bare.startswith(("|", ">")):
            raw_owner, raw_indent = node, indent
    return root, pending


def expand_dotted(root: Node) -> None:
    """Turn "a.b.c: v" keys into nested nodes so paths can be compared element-wise."""

    def visit(node: Node) -> None:
        for child in list(node.children):
            name = unquote(child.key)
            if "." in name and not child.key.startswith(("'", '"', "[")):
                parts = name.split(".")
                index = node.children.index(child)
                outer = Node(parts[0], child.indent, "", leading=child.leading, parent=node)
                current = outer
                for part in parts[1:-1]:
                    nxt = Node(part, child.indent, "", parent=current)
                    nxt.dotted = True  # type: ignore[attr-defined]
                    current.children.append(nxt)
                    current = nxt
                child.key = parts[-1]
                child.leading = []
                child.parent = current
                current.children.append(child)
                outer.dotted = True  # type: ignore[attr-defined]
                node.children[index] = outer
                visit(child)
            else:
                visit(child)

    visit(root)


FLOW_MAP = re.compile(r"^\{(.*)\}$")


def expand_flow_maps(node: Node) -> None:
    """Turn simple flow mappings such as ``per-ip: { limit: 10, window: 1m }`` into child nodes."""
    for child in node.children:
        match = FLOW_MAP.match(strip_comment(child.value))
        if match and not child.children and not child.body:
            pairs = [part.split(":", 1) for part in match.group(1).split(",") if part.strip()]
            if all(len(pair) == 2 for pair in pairs):
                child.value = ""
                child.children = [Node(k.strip(), child.indent + 2, v.strip(), parent=child) for k, v in pairs]
                continue
        expand_flow_maps(child)


def find_child(node: Node, name: str) -> Node | None:
    for child in node.children:
        if normalize(unquote(child.key)) == normalize(name):
            return child
    return None


def ensure_path(root: Node, parts: list[str]) -> Node:
    node = root
    for part in parts:
        child = find_child(node, part)
        if child is None:
            child = Node(part, 0, "", parent=node)
            node.children.append(child)
        node = child
    return node


def detach(node: Node) -> None:
    """Remove ``node``; ancestors left empty are pruned later by :func:`prune_emptied`."""
    node.parent.children.remove(node)
    parent = node.parent
    while parent is not None:
        parent.emptied = True  # type: ignore[attr-defined]
        parent = parent.parent


def is_empty(node: Node) -> bool:
    return not node.children and not node.body and strip_comment(node.value) == ""


def prune_emptied(node: Node) -> None:
    """Drop mappings that lost all their keys; keep blank separator lines for the next sibling."""
    for child in list(node.children):
        prune_emptied(child)
    kept: list[Node] = []
    carry: list[str] = []
    for child in node.children:
        if getattr(child, "emptied", False) and is_empty(child):
            carry.extend(line for line in child.leading if not line.strip())
            continue
        if carry:
            child.leading = carry[:1] + [line for line in child.leading if line.strip() or not carry]
            carry = []
        kept.append(child)
    node.children = kept


def subtree_values(node: Node, prefix: str) -> list[str]:
    if node.is_leaf():
        return [prefix]
    out: list[str] = []
    for child in node.children:
        out.extend(subtree_values(child, prefix + "." + unquote(child.key)))
    return out


def graft(root: Node, node: Node, target: str, report: Report, source: str) -> None:
    parts = target.split(".")
    parent = ensure_path(root, parts[:-1])
    existing = find_child(parent, parts[-1])
    node.key = parts[-1]
    if existing is None:
        node.parent = parent
        parent.children.append(node)
        return
    if node.is_leaf() and not node.body:
        if strip_comment(existing.value) != strip_comment(node.value) or existing.children:
            report.warn(f"{source}: {target} already set, kept the existing value and dropped {strip_comment(node.value)!r}")
        return
    if existing.is_leaf() and not existing.body and strip_comment(existing.value) == "":
        existing.children.extend(node.children)
        existing.body.extend(node.body)
        for child in node.children:
            child.parent = existing
        return
    for child in list(node.children):
        graft(root, child, target + "." + unquote(child.key), report, source + "." + unquote(child.key))
    if node.body:
        if existing.body:
            report.warn(f"{source}: {target} already set, kept the existing list")
        else:
            existing.body.extend(node.body)


def scalar_text(node: Node) -> str:
    return strip_comment(node.value)


def list_items(node: Node) -> list[str]:
    value = scalar_text(node)
    if value.startswith("[") and value.endswith("]"):
        return [unquote(v) for v in value[1:-1].split(",") if v.strip()]
    if value:
        return [unquote(v) for v in value.split(",") if v.strip()]
    return [unquote(line.strip()[1:].strip()) for line in node.body if line.strip().startswith("-")]


def migrate_yaml_tree(root: Node, rules: RuleSet, report: Report) -> None:
    quotas: dict[str, dict[str, str]] = {}
    appends: dict[str, list[str]] = {}

    def postorder(node: Node) -> list[Node]:
        out: list[Node] = []
        for child in list(node.children):
            out.extend(postorder(child))
        if node.parent is not None:
            out.append(node)
        return out

    for node in postorder(root):
        if node.parent is None or node not in node.parent.children:
            continue
        path = node.path()
        rule = rules.exact(path)
        if rule is None:
            continue
        if rule.kind == "rename":
            report.change(f"{path} -> {rule.target}")
            detach(node)
            graft(root, node, rule.target, report, path)
        elif rule.kind == "remove":
            leftovers = subtree_values(node, path)
            meaningful = node.children or node.body or scalar_text(node)
            detach(node)
            if meaningful:
                report.warn(f"{', '.join(leftovers)}: removed ({rule.note})")
        elif rule.kind in ("quota-limit", "quota-window"):
            slot = quotas.setdefault(rule.target, {})
            slot["limit" if rule.kind == "quota-limit" else "window"] = scalar_text(node)
            report.change(f"{path} -> {rule.target}")
            detach(node)
        elif rule.kind == "append":
            enabled = is_true(node.value)
            detach(node)
            if enabled:
                appends.setdefault(rule.target, []).append(rule.item)
                report.change(f"{path}=true -> {rule.target} (+{rule.item})")
            else:
                report.change(f"{path}: removed (false is the default)")

    for target, slot in quotas.items():
        value = quota_value(target, slot.get("limit"), slot.get("window"))
        parts = target.split(".")
        parent = ensure_path(root, parts[:-1])
        existing = find_child(parent, parts[-1])
        if existing is not None:
            if existing.children:
                report.warn(f"{target}: nested keys left in place, set {value!r} by hand")
                continue
            existing.value = value
        else:
            parent.children.append(Node(parts[-1], 0, value, parent=parent))

    for target, items in appends.items():
        parts = target.split(".")
        parent = ensure_path(root, parts[:-1])
        existing = find_child(parent, parts[-1])
        if existing is None:
            existing = Node(parts[-1], 0, "", parent=parent)
            parent.children.append(existing)
        merged = list_items(existing)
        merged += [item for item in items if item not in merged]
        existing.value = ""
        existing.body = [f"- {item}" for item in merged]
        existing.list_reindent = True  # type: ignore[attr-defined]


def render(node: Node, indent: int, step: int, out: list[str]) -> None:
    for child in node.children:
        delta = indent - child.indent
        for line in child.leading:
            out.append(reindent(line, delta) if line.strip() else line)
        value = child.value
        header = " " * indent + child.key + ":" + ((" " + value) if value.strip() else "")
        out.append(header.rstrip() if not value.strip() else header)
        if getattr(child, "list_reindent", False):
            out.extend(" " * (indent + step) + line.strip() for line in child.body)
        else:
            body_delta = indent - child.indent
            for line in child.body:
                out.append(reindent(line, body_delta) if line.strip() else line)
        render(child, indent + step, step, out)


def reindent(line: str, delta: int) -> str:
    if delta == 0:
        return line
    current = len(line) - len(line.lstrip(" "))
    return " " * max(0, current + delta) + line.lstrip(" ")


def detect_step(lines: list[str]) -> int:
    for line in lines:
        stripped = line.lstrip(" ")
        if stripped and not stripped.startswith("#") and len(line) != len(stripped):
            return len(line) - len(stripped)
    return 2


def migrate_yaml(text: str, rules: RuleSet, report: Report) -> str:
    documents = re.split(r"(?m)^(---[^\n]*)\n", text)
    # re.split keeps separators at odd indexes
    out_parts: list[str] = []
    for index, part in enumerate(documents):
        if index % 2 == 1:
            out_parts.append(part + "\n")
            continue
        lines = part.split("\n")
        trailing_newline = part.endswith("\n")
        if trailing_newline:
            lines = lines[:-1]
        if "chaos" not in part.lower():
            out_parts.append(part)
            continue
        before = len(report.changes) + len(report.warnings)
        root, tail = parse_yaml_document(lines)
        expand_dotted(root)
        expand_flow_maps(root)
        migrate_yaml_tree(root, rules, report)
        prune_emptied(root)
        if len(report.changes) + len(report.warnings) == before:
            out_parts.append(part)
            continue
        step = detect_step(lines)
        rendered: list[str] = []
        render(root, 0, step, rendered)
        rendered.extend(tail)
        out_parts.append("\n".join(rendered) + ("\n" if trailing_newline or rendered else ""))
    return "".join(out_parts)


# --------------------------------------------------------------------------- main


def iter_files(paths: list[str]):
    for raw in paths:
        path = Path(raw)
        if path.is_file():
            yield path
        elif path.is_dir():
            for dirpath, dirnames, filenames in os.walk(path):
                dirnames[:] = [d for d in dirnames if d not in {"target", ".git", "node_modules", "build"}]
                for name in sorted(filenames):
                    if CONFIG_FILE.match(name):
                        yield Path(dirpath) / name
        else:
            print(f"skip {raw}: not found", file=sys.stderr)


def migrate_text(name: str, text: str, rules: RuleSet, report: Report) -> str:
    if name.endswith(".properties"):
        return migrate_properties(text, rules, report)
    return migrate_yaml(text, rules, report)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Migrate renamed or removed chaos configuration keys.")
    parser.add_argument("paths", nargs="+", help="configuration files or directories")
    parser.add_argument("--dry-run", action="store_true", help="print the changes without writing files")
    parser.add_argument("--mapping", default=str(DEFAULT_MAPPING), help="rename table (renamed-properties.properties)")
    args = parser.parse_args(argv)

    rules = RuleSet(load_rules(Path(args.mapping)))
    changed = 0
    for path in iter_files(args.paths):
        text = path.read_text(encoding="utf-8")
        report = Report()
        result = migrate_text(path.name, text, rules, report)
        if not report.changes and not report.warnings:
            continue
        print(f"{path}:")
        for line in report.changes:
            print(f"  {line}")
        for line in report.warnings:
            print(f"  WARN {line}")
        if result != text:
            changed += 1
            if not args.dry_run:
                path.write_text(result, encoding="utf-8")
    print(("would change" if args.dry_run else "changed") + f" {changed} file(s)")
    return 0


if __name__ == "__main__":
    sys.exit(main())
