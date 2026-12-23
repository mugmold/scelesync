import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from release import commits_between, latest_tag, next_version, release_notes


class ReleaseTest(unittest.TestCase):
    def test_version_selection(self):
        self.assertEqual(latest_tag(["build-18", "v1.2.0", "v1.10.0", "v2.0.0-rc.1"]), "v1.10.0")
        self.assertIsNone(latest_tag(["build-18"]))
        self.assertEqual(next_version(None, []), "1.0.0")
        self.assertEqual(next_version("v1.0.0", [("a", "fix: repair sync", "")]), "1.0.1")
        self.assertEqual(next_version("v1.0.1", [("a", "feat(ui): add calendar", ""), ("b", "fix: refresh", "")]), "1.1.0")
        self.assertEqual(next_version("v1.1.0", [("a", "refactor!: change format", "")]), "2.0.0")
        self.assertEqual(next_version("v1.1.0", [("a", "fix: migrate cache", "BREAKING CHANGE: format")]), "2.0.0")

    @patch("release.git")
    def test_reads_all_commits_including_multiline_bodies(self, git):
        git.return_value = "a\0feat: add tasks\0Details\nMore\n\0\nb\0fix: refresh\0\0"
        self.assertEqual(commits_between("v1.0.0", "HEAD"), [("a", "feat: add tasks", "Details\nMore"), ("b", "fix: refresh", "")])

    @patch("release.git", return_value="")
    def test_notes_include_every_change_and_compare_link(self, _git):
        commits = [("abcdef012", "feat: add tasks", "Supports forums"), ("098765abc", "fix: refresh", ""), ("fedcba321", "refactor: split sync", ""), ("123456789", "docs: add preview", "")]
        notes = release_notes("v1.0.0", "abcdef012", "1.1.0", commits, "owner/repo", 1022)
        for phrase in ["### Features", "### Bug fixes", "### Refactoring", "### Documentation", "Supports forums", "v1.0.0...v1.1.0", "1022", "SceleSync.apk.sha256"]:
            self.assertIn(phrase, notes)

    def test_plans_initial_and_followup_releases_and_skips_published_commits(self):
        script = Path(__file__).with_name("release.py").resolve()
        with tempfile.TemporaryDirectory() as directory:
            repo = Path(directory)

            def git(*args):
                return subprocess.check_output(["git", "-C", directory, *args], text=True).strip()

            def commit(message):
                git("add", "docs")
                git("commit", "-qm", message)
                return git("rev-parse", "HEAD")

            def plan(head):
                subprocess.run([sys.executable, str(script), "--head", head, "--repository", "owner/repo",
                                "--build-number", "1022", "--output", "plan.txt", "--notes", "notes.md"],
                               cwd=repo, check=True)
                return (repo / "plan.txt").read_text()

            git("init", "-q")
            git("config", "user.name", "Release test")
            git("config", "user.email", "release-test@example.invalid")
            notes = repo / "docs/changes"
            notes.mkdir(parents=True)
            (notes / "initial-release.md").write_text("Initial features\n")
            initial = commit("feat: add coursework")
            self.assertEqual(plan(initial), "publish=true\nversion=1.0.0\n")
            self.assertIn("Initial features", (repo / "notes.md").read_text())
            git("tag", "v1.0.0")

            (notes / "sync.md").write_text("Refresh after reconnecting\n")
            fix = commit("fix: recover sync")
            self.assertEqual(plan(fix), "publish=true\nversion=1.0.1\n")
            self.assertIn("Refresh after reconnecting", (repo / "notes.md").read_text())
            git("tag", "v1.0.1")

            self.assertEqual(plan(fix), "publish=false\n")
            self.assertEqual(plan(initial), "publish=false\n")

            (notes / "calendar.md").write_text("Upcoming events\n")
            feature = commit("feat: add calendar")
            self.assertEqual(plan(feature), "publish=true\nversion=1.1.0\n")
            self.assertNotIn("Refresh after reconnecting", (repo / "notes.md").read_text())


if __name__ == "__main__":
    unittest.main()
