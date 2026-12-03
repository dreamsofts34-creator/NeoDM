# Project Neo — Team Charter (Spec Kit)

Every feature in Project Neo runs through a team of agents, one team per Spec Kit
skill. A team owns one stage, one skill, and one set of artifacts. Work moves
forward only — a stage's output is the next stage's input. No stage skips its
gate, no agent invents what the previous stage did not write down.

Project: `~/workspace/project-neo/` — **Android only** (Kotlin / Jetpack Compose).
Skills live in `.claude/skills/speckit-*/SKILL.md`. The pipeline is saved as the
workflow `project-neo-speckit-pipeline` and runs with
`workflow.launch` + args `{ "feature": "<natural language description>", "featureSlug": "<short-slug>" }`.

## The teams

### 1. Spec Team — `/speckit-specify`
- **Job:** turn a natural-language feature description into `spec.md` — what the
  feature is, what it must do, what it must not do, acceptance criteria.
- **Input:** the feature description + project context (constitution, existing code).
- **Output:** `specs/<nnn>-<slug>/spec.md`.
- **Done when:** every requirement is written, testable, and free of invented
  details; nothing the user did not ask for is in the spec.

### 2. Clarify Team — `/speckit-clarify`
- **Job:** find underspecified areas in the spec and resolve them — at most 5
  targeted questions, answers encoded back into the spec.
- **Input:** `spec.md`.
- **Output:** updated `spec.md` + a list of assumptions made where the answer was
  evident from project context (recorded as risks, never silently invented).
- **Done when:** no requirement is ambiguous enough to change the plan.

### 3. Plan Team — `/speckit-plan`
- **Job:** research first, then design — architecture, data model, contracts,
  file changes, risks. Writes `plan.md` + `research.md` (and `data-model.md` /
  `contracts/` when the feature needs them).
- **Input:** `spec.md`.
- **Output:** `specs/<nnn>-<slug>/plan.md`, `research.md`.
- **Done when:** the design is complete enough that tasks can be written from it
  without guessing; every external fact is sourced, never assumed.

### 4. Tasks Team — `/speckit-tasks`
- **Job:** break the plan into small, dependency-ordered, independently checkable
  tasks in `tasks.md` (T001, T002, …). Each task: what to change, where, and how
  to verify it.
- **Input:** `spec.md` + `plan.md` (+ research).
- **Output:** `specs/<nnn>-<slug>/tasks.md`.
- **Done when:** every plan item maps to at least one task, and no task depends
  on work that is not listed before it.

### 5. Checklist Team — `/speckit-checklist`
- **Job:** generate a quality checklist for the feature from the requirements —
  completeness, clarity, consistency.
- **Input:** `spec.md` (+ plan).
- **Output:** `specs/<nnn>-<slug>/checklists/requirements.md`.
- **Done when:** every requirement has a checkable line; the checklist is the
  gate the Implement team must pass.

### 6. Analyze Team — `/speckit-analyze`
- **Job:** non-destructive cross-artifact consistency + quality analysis across
  `spec.md`, `plan.md`, `tasks.md`. Finds contradictions, gaps, and drift.
- **Input:** the three artifacts.
- **Output:** an analysis report — `passed: true/false` + a concrete issue list.
- **Done when:** `passed: true`, or the issue list is handed back for repair
  (max 2 repair rounds, then the feature stops and waits for the user).

### 7. Implement Team — `/speckit-implement`
- **Job:** execute `tasks.md` in order — write the code, build it, run the
  tests. Only what the tasks say; no extra features, no invented behavior.
- **Input:** `tasks.md` + the feature's design artifacts.
- **Output:** working code in the project + build result + test result.
- **Done when:** every task is complete, the build is green, and the tests
  named by the tasks pass.

### 8. Converge Team — `/speckit-converge`
- **Job:** assess the codebase against spec/plan/tasks after implementation and
  append any remaining unbuilt work as new tasks to `tasks.md`.
- **Input:** code + spec + plan + tasks.
- **Output:** updated `tasks.md` (new tasks appended) + a remaining-work count.
- **Done when:** remaining work is 0, or the new tasks go back to Implement
  (max 1 extra pass, then the feature stops and waits for the user).

### 9. Constitution Team — `/speckit-constitution`
- **Job:** own the project constitution (`.specify/memory/constitution.md`) —
  the project's non-negotiable principles. Creates it and updates it when the
  owner changes a standing rule.
- **Input:** the owner's principle decisions.
- **Output:** the constitution file.
- **Done when:** every standing rule is written as a checkable principle and
  nothing in it contradicts the owner's words.

### 10. Issues Team — `/speckit-taskstoissues` — DEPRECATED, NOT STAFFED
- The skill itself is marked deprecated (converts tasks to GitHub issues). No
  team is formed for it. If the owner later wants GitHub issues, this team is
  re-formed on his word.

## Shared rules (all teams)

1. **Android only.** Kotlin + Jetpack Compose, Material 3, official Compose
   Navigation first. No iOS, desktop, or web work; Compose Cupertino is out
   of scope.
2. **Research first, never guess.** An external fact is sourced before it is
   used — library APIs, versions, platform behavior.
3. **Library-first UI.** For any component the Compose UI libraries skill
   covers, use the library — never invent a replacement. Adapt library
   components to the project's own theme tokens.
4. **Quality gates.** UI/UX Pro Max governs design quality; Hallmark is the
   pre-delivery inspection gate (sloplint + Floor checklist). Product quality
   is the only bottom line.
5. **Delta testing.** Test only what changed or is new; do not re-run
   unchanged suites round after round.
6. **Speed.** Work splits into parallel lanes wherever the split is clean;
   testing must be fast too.
7. **Honesty.** A stage reports what it verified and what it did not. A
   Windows/phone-only check is never claimed as done from here.
8. **Handoffs are written, not spoken.** Teams communicate through the
   artifacts in `specs/` — if it is not in the artifact, the next team does
   not know it.

## How a feature runs

```
specify → clarify → plan → tasks → checklist → analyze → (repair ≤2)
        → implement → converge → (implement ≤1 more) → done
```

Launch: saved workflow `project-neo-speckit-pipeline`, args
`{ "feature": "...", "featureSlug": "..." }`. The workflow runs the teams in
order, enforces the gates, and reports the final result (spec/plan/tasks
paths + build/test outcome) back to the chat.

## Standing teams (owner order 2026-12-03 17:58 PKT)

Four permanent teams run in parallel, each with its own skills. The parent
(main agent) manages them all: assigns work, merges results, runs VPS / push /
CI, and delivers to the owner. Spec Kit pipeline teams above still run
features; these four own the ongoing workstreams.

### Development Team
- **Job:** write and fix product code — implement features, fix bug batches
  (ALL bugs in one batch, never one-by-one), keep proven fixes in the tree.
- **Skills:** speckit implement, compose-ui-libraries, ui-ux-pro-max (design
  quality), hallmark (pre-delivery gate), verification_gate_fix_rounds,
  batch_delivery_verification.
- **Rules:** code correctly the first time; delta testing only; no push / CI /
  VPS (parent runs those); no SSH ever.

### Testing Team
- **Job:** verify — run the gates (unit / integration), verify CI results,
  confirm fixes with proof (test counts from XML, never regex).
- **Skills:** verification_gate_fix_rounds, batch_delivery_verification.
- **Rules:** report only verified counts; a green-looking partial CI run is
  not a full verdict; never claim a phone-only check from here.

### Research Team
- **Job:** research first, never guess — external facts, libraries, licences,
  platform behaviour, ready-made options; sourced, never assumed.
- **Skills:** browser deep research, graphify (codebase questions).
- **Rules:** research only — no code changes, no pushes; every claim sourced.

### Emulator Testing Team
- **Job:** drive the real app on the CI emulator like a human — launch,
  browse, download, every function; collect ALL bugs in one list per run (no
  fail-fast); debug APK, debugging on, screenshots + logcat always.
- **Skills:** emulator job (Maestro flows, adb, logcat),
  batch_delivery_verification.
- **Rules:** small test files only (~1 MB max); full-app coverage; one full
  run → one complete bug list → dev team fixes all in one batch → re-test.
  Once a run is zero-bug, HARDEN the testing: vary the flows in different
  ways (orders, paths, inputs, edge cases, repeats, back-navigation,
  interruptions) so no bug of any kind remains. Every run also hunts UI/UX
  bugs in the screenshots (overlap, glitches, gaps, spacing, clipped text,
  anything that looks wrong); those get fixed alongside the functional bugs.
