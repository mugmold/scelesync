"""plan a semantic Android release and document everything since the previous tag."""

import argparse
import re
import subprocess
from pathlib import Path

VERSION = re.compile(r"v(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)")
CONVENTIONAL = re.compile(r"^(?P<type>\w+)(?:\([^)]+\))?(?P<breaking>!)?: (?P<description>.+)$")
SECTIONS = {
    "feat": "Features",
    "fix": "Bug fixes",
    "ui": "Interface and experience",
    "ux": "Interface and experience",
    "perf": "Performance",
    "refactor": "Refactoring",
    "docs": "Documentation",
    "test": "Tests",
    "ci": "Build and release",
    "build": "Build and release",
    "chore": "Maintenance",
    "style": "Maintenance",
}


def git(*args):
    return subprocess.check_output(["git", *args], text=True).rstrip("\n")


def version_tuple(tag):
    match = VERSION.fullmatch(tag)
    return tuple(map(int, match.groups())) if match else None


def latest_tag(tags):
    return max((tag for tag in tags if version_tuple(tag)), key=version_tuple, default=None)


def commits_between(base, head):
    revision = f"{base}..{head}" if base else head
    raw = git("log", "--reverse", "--format=%H%x00%s%x00%b%x00", revision)
    fields = raw.split("\0")
    return [(fields[i].strip(), fields[i + 1], fields[i + 2].strip()) for i in range(0, len(fields) - 1, 3)]


def next_version(base, commits):
    if base is None:
        return "1.0.0"

    major, minor, patch = version_tuple(base)
    matches = [CONVENTIONAL.fullmatch(subject) for _, subject, _ in commits]
    breaking = any(match and match["breaking"] for match in matches) or any(
        re.search(r"^BREAKING[ -]CHANGE:", body, re.MULTILINE) for _, _, body in commits
    )
    if breaking:
        return f"{major + 1}.0.0"
    if any(match and match["type"] == "feat" for match in matches):
        return f"{major}.{minor + 1}.0"
    return f"{major}.{minor}.{patch + 1}"


def release_notes(base, head, version, commits, repository, build_number):
    lines = [f"## SceleSync v{version}", "", "**Android 12 or newer.** Download `SceleSync.apk` below to install or update the app.", ""]
    if base is None:
        lines += [git("show", f"{head}:docs/changes/initial-release.md"), ""]

    grouped = {}
    for sha, subject, body in commits:
        match = CONVENTIONAL.fullmatch(subject)
        section = SECTIONS.get(match["type"], "Other changes") if match else "Other changes"
        title = match["description"] if match else subject
        grouped.setdefault(section, []).append((sha, title, body))
    lines.extend(["## Changes", ""])
    for section in dict.fromkeys([*SECTIONS.values(), "Other changes"]):
        if section not in grouped:
            continue
        lines.extend([f"### {section}", ""])
        for sha, title, body in grouped[section]:
            lines.append(f"- {title} ([{sha[:7]}](https://github.com/{repository}/commit/{sha}))")
            if body:
                lines.extend(f"  {line}" if line else "" for line in body.splitlines())
        lines.append("")

    if base:
        files = git("diff", "--name-only", "--diff-filter=AM", base, head, "--", "docs/changes/").splitlines()
        details = [git("show", f"{head}:{path}") for path in files if path.endswith(".md") and path != "docs/changes/initial-release.md"]
        if details:
            lines.extend(["## Release details", "", *details, ""])
    history_url = f"https://github.com/{repository}/compare/{base}...v{version}" if base else f"https://github.com/{repository}/commits/{head}"
    lines.extend(["## Build information", "", f"- Android version code: `{build_number}`", f"- Source commit: `{head}`", f"- [Full change history]({history_url})", "- SHA-256 checksum is available as `SceleSync.apk.sha256`.", ""])
    return "\n".join(lines)


def is_ancestor(ancestor, head):
    result = subprocess.run(["git", "merge-base", "--is-ancestor", ancestor, head], check=False)
    if result.returncode not in (0, 1):
        result.check_returncode()
    return result.returncode == 0


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--head", required=True)
    parser.add_argument("--repository", required=True)
    parser.add_argument("--build-number", required=True, type=int)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--notes", required=True, type=Path)
    args = parser.parse_args()

    base = latest_tag(git("tag", "--list", "v*").splitlines())
    head = git("rev-parse", args.head)
    if base and is_ancestor(head, base):
        args.output.write_text("publish=false\n")
        return
    if base and not is_ancestor(base, head):
        raise SystemExit(f"Latest release {base} is outside the current commit history.")

    commits = commits_between(base, head)
    version = next_version(base, commits)
    args.notes.write_text(release_notes(base, head, version, commits, args.repository, args.build_number), encoding="utf-8")
    args.output.write_text(f"publish=true\nversion={version}\n")


if __name__ == "__main__":
    main()
