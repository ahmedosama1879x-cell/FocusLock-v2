# FocusLock-v2 Agent Harness Map

## Core Rules
1. When repository documentation and existing code disagree, follow the conventions used in the existing code, and in your final reply list each inconsistency found.
2. Cap automated edit-test repair loops at 3 cycles; if verification still fails on cycle 3, stop immediately and report the minimal diff, exact failing assertion, and root-cause hypothesis.
3. Treat existing unit tests as read-only unless explicitly instructed to edit them; if a specification conflicts with existing tests or protected files, stop and flag the conflict for human review instead of weakening assertions or bypassing checks.
4. Prefer repo-local CLI verification (`bash scripts/run_domain_tests.sh` and `python3 scripts/focuslock_audit.py`) with truncated failure-only output over raw Gradle stdout dumps or `gh run watch` polling loops.

## Pointers
- Verify: `bash scripts/run_domain_tests.sh`
- Audit: `python3 scripts/focuslock_audit.py --base <rev>`
- Protected files (do not edit unless explicitly instructed): `AndroidManifest.xml`, `build.gradle.kts`
