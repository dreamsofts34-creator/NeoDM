# Requirements Checklist (generic — Spec Kit quality gate)

## Content Quality
- [ ] No implementation details leak into user stories (stories describe behaviour, not code).
- [ ] All technical terms are defined in the Terminology section and used identically everywhere.
- [ ] No contradictory requirements between spec, plan, research, data-model, and contracts.
- [ ] No unverified claim is presented as fact (research figures carry sources; NeoDM measurements are marked as measurements).

## Requirement Completeness
- [ ] Every user story has an Independent Test and Acceptance Scenarios.
- [ ] Every FR has at least one task; every SC has at least one test task (see tasks.md Coverage tables).
- [ ] Every edge case has a decided behaviour (not "TBD" without an owner).
- [ ] Every adopted default names the decision and its reason.

## Feature Readiness
- [ ] Scope boundary names what is NOT built and which phase owns it.
- [ ] Prerequisites (Phases 3/4/5 artefacts) are named per story.
- [ ] The combined verification gate + proof are defined (one gate, one proof, after the full build).
- [ ] On-device rows are listed as OPEN, never claimed.

## Notes
- This file is the generic checklist. `phase-6-7.md` is the feature-specific checklist (CHK001–CHK030).
