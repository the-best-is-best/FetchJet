# FetchJet handoff

Use [AGENTS.md](AGENTS.md) for project rules. Follow the owner's requested task. For roadmap work, handle one numbered step and open only its entry and relevant verification notes in [PLAN.md](PLAN.md).

| Task | Start here |
| --- | --- |
| New planned feature | Step 23 covers user-friendly download errors, next actions, and ⓘ help. |
| Android browser reliability | Step 11 remains open for scroll restoration in FetchJet's in-app browser. The external Firefox report is a separate section and used 2.2.1-debug. |
| Repeat browser link | Step 22 is implemented. Windows Release corehost passed 55/55. Read its entry for browser and device verification. |
| Windows development build | Run `pwsh -NoProfile -File .\desktopNative\build-fast.ps1` from the repo root. Output is `build/windows-fast/Release/FetchJet.exe`. See the Windows desktop build timing section for measurements and Release guidance. |
| iOS or iPadOS tests | Deferred by the owner. |

Before editing, check the worktree for existing changes and preserve them. Report changed files, checks passed, and checks still pending. Update the selected step in PLAN.md after verification. Update this handoff only when the starting point or a blocker changes.

## Prompt for a new chat

```text
Repo: E:\tbib\FetchJet. Read HANDOFF.md and AGENTS.md. My task: [one step number, file path, or concrete change]. For a roadmap step, read only its PLAN.md entry and relevant verification notes. Follow the repo's file-access rules, verify locally, and report what changed, what passed, and what is pending.
```
