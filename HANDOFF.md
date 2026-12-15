# FetchJet handoff

Start with [AGENTS.md](AGENTS.md) and [current priorities](PLAN.md#current-priorities). Work on one numbered step per task, starting with the first unchecked P0. Use the [release roadmap](.dev/docs/final-roadmap.md) for scope. Hugging Face model downloads are deferred without a target version.

- Windows development build: `pwsh -NoProfile -File .\desktopNative\build-fast.ps1`. Run `build/windows-fast/Release/FetchJet.exe`. Use a Release core for benchmarks.
- [Prior checks](PLAN.md#reliability-checks) · [Mac handoff](HANDOFF-MAC-2.3.0.md) · [Queue scope](ROADMAP-2.4.0.md#240-queue-scope).

Before editing, check the worktree for existing changes and preserve them. Report changed files, checks passed, and checks still pending. Update the selected step in PLAN.md after verification. Update this handoff only when the starting point or a blocker changes.

## Prompt for a new chat

```text
Repo: E:\tbib\FetchJet. Read HANDOFF.md and AGENTS.md. My task: [one step number, file path, or concrete change]. For a roadmap step, read only its PLAN.md entry and relevant verification notes. Follow the repo's file-access rules, verify locally, and report what changed, what passed, and what is pending.
```
