# FetchJet 2.4.0 — Named queues and scheduling

Updated 2026-12-15. [Current priorities](PLAN.md#current-priorities) cover the 2.3.x reliability work first. Use the queue scope below for 2.4.0.

### 2.4.0 queue scope

1. **Start policy (Step 34).** Decide whether Start Now changes order only or can override a limit. Document how a manual start interacts with a stopped queue and test it with every slot occupied.
2. **Migration and order.** Load old tasks into a default queue. Preserve IDs, paths, partial bytes and scheduled times. Move and reorder tasks, restart twice and verify stable membership without duplicates.
3. **Concurrency.** Apply independent queue limits and the global cap to ordinary starts, Resume All and retries. With two busy queues, verify slot counts as tasks finish, pause or fail. Exercise the manual policy from Step 34.
4. **Schedules.** Test overlapping start and stop windows, reopening inside and outside each window, and manually paused tasks. A restart must never enqueue the same task twice.

HLS correctness work is tracked separately in Steps 26, 27 and 32.

[Shared release roadmap](.dev/docs/final-roadmap.md#ترتيب-الإصدارات)

## Implementation order

Follow the numbered queue scope above. For each batch, verify normal startup and recovery before moving on.

## P1. Windows baseline and performance verification

See [Windows measurements](PLAN.md#windows-baseline) and Step 33 for mixed HTTP/HLS load. Reuse the same fixtures, limits and timing boundaries. Compare output hashes and refusal counts.

## Unscheduled ideas

Recurring sync, Windows extension setup, remote ZIP preview, saved Grabber projects, advanced HLS and gallery-dl evaluation have no target version. Original IDM measurements, scenarios and backlog details are available with `git show 0062e66:ROADMAP-2.4.0.md`.

## Release verification

- [ ] Verify migration, ordering, concurrency, manual starts and overlapping schedules with a pre-upgrade task cache and a fresh profile.
- [ ] Run shared JVM tests, desktop core/host checks on Windows, macOS, and Linux, and an Android build plus download smoke test.
- [ ] On a Mac, run iOS shared-engine smoke checks for any changes that reach iOS. Record every iOS/Swift change that still needs a Mac or device test.
- [ ] Record benchmark results and test coverage in the release work list before selecting which experiments ship.
