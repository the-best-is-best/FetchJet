# FetchJet handoff

Use [AGENTS.md](AGENTS.md) for project rules. Follow the owner's requested task. For roadmap work, handle one numbered step and open only its entry and relevant verification notes in the selected release plan.

## Current entry point

Start with [2.4.0 step 0.1](ROADMAP-2.4.0.md#baseline) unless the owner selects a step. Capture local and untracked work before changes. Use the step number for scheduling and the audit ID for evidence. Earlier reviewer priorities are historical. See [release scope](.dev/docs/final-roadmap.md#ترتيب-الإصدارات) for the split with [2.5.0](ROADMAP-2.5.0.md).

Record normal and recovery checks, platform, build and open gaps on the selected step. Keep unverified steps open. Advance this entry point only after verification.

## Prior evidence and build shortcuts

| Task | Start here |
| --- | --- |
| Download error messages | Done in 2.3.0; Windows regression test: `desktopNative/tests/corehost/test_errors.py`. |
| Android browser reliability | Closed in 2.3.0 (scroll restoration passed on the Galaxy A56). The external Firefox report is a separate section and used 2.2.1-debug. |
| Repeat browser link | Implemented in 2.3.0. Windows Release corehost passed 55/55. |
| Windows development build | Run `pwsh -NoProfile -File .\desktopNative\build-fast.ps1` from the repo root. Output is `build/windows-fast/Release/FetchJet.exe`. |
| iOS or iPadOS tests | Run on the Mac on 2026-12-06. Closed in 2.3.0 (outside-app paste and background engine are not supported on the simulator, not verified). Groups in Hidden were checked by the owner. Windows build of the shared changes: the 401 flow and the add/media/grab suites passed (closed 2026-12-08). iPad is counted from iPhone results. |

Before editing, check the worktree for existing changes and preserve them. Report changed files, checks passed, and checks still pending. Update this handoff only when the starting point or a blocker changes.

## Prompt for a new chat

```text
Repo: E:\tbib\FetchJet. Read HANDOFF.md and AGENTS.md. My task: [one step number, file path, or concrete change]. For a roadmap step, read only its release roadmap entry and relevant verification notes. Follow the repo's file-access rules, verify locally, and report what changed, what passed, and what is pending.
```
