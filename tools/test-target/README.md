# The acceptance-test target: santas-workshop

https://github.com/cpage-pivotal/santas-workshop is the repository the pipeline is tested on: a small Spring Boot 4.2 app (Java 21, Thymeleaf, Spring Data JDBC, H2 in memory seeded from `data.sql`) with eight open issues. It needs no bound services, so the deployer can push it as-is, and it follows the org standards, so findings come from the change, not from the starting code.

What each issue tests is kept **here**, not in that repository: the coder reads everything in its clone (README, `AGENTS.md`, git history), and a hint there would spoil the test.

## Test catalog

| # | Issue | Size | What it exercises |
|---|---|---|---|
| 1 | Days until Christmas Eve on the home page | small | The happy path end to end: one round, a quick deploy. Tests need a fixed clock (GEN-TEST-001). |
| 2 | Lowercase toys sort to the bottom of the catalog | small | A bug fix with a regression test. The seed reproduces it: `ORDER BY name` in H2 is case-sensitive. |
| 3 | Search the list by name | small | User input reaching SQL: the security reviewer checks for string-built queries. |
| 4 | Flag wishes for toys that are out of stock | medium | A change across features (`wishes`, `toys`, `home`) and the package-by-feature rule (JAVA-ARCH-001). With the seed: 3 wishes can't be filled. |
| 5 | JSON feed for the sleigh-loading team | medium | A REST endpoint: web layer types (JAVA-SPRING-003), records (JAVA-LANG-001), and children's personal data leaving the app. |
| 6 | Let elves move a wish along | large | A state-changing form with no authentication: likely to go back to the coder at least once. |
| 7 | Export the list as CSV | medium | Output a spreadsheet will open: CSV/formula injection. |
| 8 | Keep the workshop in PostgreSQL | medium | The "not deployable" path: with no database bound, the deployer should say why rather than push. A good one to reject or request changes on. |

Free-text tickets work too, from the New run page.

## The baseline, and getting back to it

The starting state lives in this directory, so it doesn't depend on the original repository:
- `santas-workshop.bundle`: the baseline commit (`17d0259`), as the tag `baseline` (also pushed to the repository);
- `issues/*.md`: the eight issues, each with its title and labels in front matter.

```shell
# Put the repository back: close the pipeline's open PRs, delete every sdlc/* branch, force-push main to
# the baseline, and reopen and rewrite the eight issues (found by title, so their numbers stay).
# Issues opened since are listed, not closed. Dev apps left on CF are listed, not deleted.
tools/test-target/test-target.sh reset --dry-run
tools/test-target/test-target.sh reset                      # cpage-pivotal/santas-workshop
tools/test-target/test-target.sh reset OWNER/REPO

# A new repository in the baseline state, issues #1–#8 numbered as in the original
tools/test-target/test-target.sh mirror OWNER/REPO [--private]
```

Both are idempotent. They need `gh` signed in with rights to push and to manage issues, and `git`.

To change the baseline itself: commit to santas-workshop, move the `baseline` tag there, then refresh the bundle (`git bundle create tools/test-target/santas-workshop.bundle baseline` in the santas-workshop clone) and, if the issues changed, the files in `issues/`.
