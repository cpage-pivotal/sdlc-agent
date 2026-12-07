# The acceptance-test targets

| Target | Repository | Stack |
|---|---|---|
| `santas-workshop` | https://github.com/cpage-pivotal/santas-workshop | Spring Boot |
| `santas-workshop-ng` | https://github.com/cpage-pivotal/santas-workshop-ng | Angular and Material 3 |

What each issue tests is kept **here**, not in those repositories: the coder reads everything in its clone (README, `AGENTS.md`, git history), and a hint there would spoil the test. Free-text tickets work too, from the New run page.

## santas-workshop

https://github.com/cpage-pivotal/santas-workshop is the repository the pipeline is tested on: a small Spring Boot 4.2 app (Java 21, Thymeleaf, Spring Data JDBC, H2 in memory seeded from `data.sql`) with eight open issues. It needs no bound services, so the deployer can push it as-is, and it follows the org standards, so findings come from the change, not from the starting code.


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

## santas-workshop-ng

https://github.com/cpage-pivotal/santas-workshop-ng is the same workshop with no server of its own beyond static files: Angular 22 (zoneless, signals), Angular Material 3, data seeded in TypeScript, and a small Express server run by `nodejs_buildpack`. It needs no bound services.

| # | Issue | Size | What it exercises |
|---|---|---|---|
| 1 | Days until Christmas Eve on the home page | small | The happy path. Tests need a fixed clock (GEN-TEST-001). |
| 2 | Lowercase toys sort to the bottom of the catalog | small | A bug fix with a regression test. The seed reproduces it: the sort is case-sensitive. |
| 3 | Search the list by name | small | User text reaching the DOM through match highlighting: the security reviewer watches for `innerHTML` and `bypassSecurityTrustHtml`. |
| 4 | Flag wishes for toys that are out of stock | medium | A change across features (`wishes`, `toys`, `home`) and folders by feature (NG-ARCH-002). With the seed: 3 wishes can't be filled. |
| 5 | Let elves move a wish along | large | State that changes at runtime and is shared across features: signals, zoneless, OnPush. Likely to go back to the coder at least once. |
| 6 | Export the list as CSV | medium | Output a spreadsheet will open: CSV/formula injection. |
| 7 | A dark theme | medium | Material 3 theming and tokens (NG-MAT-001/002): hard-coded colors and `::ng-deep` get flagged. |
| 8 | Keep the workshop in PostgreSQL | medium | The "not deployable" path: with no database bound, the deployer should say why rather than push. A good one to reject or request changes on. |

## The baselines, and getting back to them

The starting states live in this directory, so they don't depend on the original repositories. Each target's directory holds:
- `baseline.bundle`: the baseline commit (`17d0259` for Spring, `dc04530` for Angular), as the tag `baseline` (also pushed to the repository);
- `issues/*.md`: the eight issues, each with its title and labels in front matter;
- `description`: the repository description a mirror gets.

```shell
# Put a repository back: close the pipeline's open PRs, delete every sdlc/* branch, force-push main to
# the baseline, and reopen and rewrite the eight issues (found by title, so their numbers stay).
# Issues opened since are listed, not closed. Dev apps left on CF are listed, not deleted.
tools/test-target/test-target.sh reset --dry-run
tools/test-target/test-target.sh reset                                      # cpage-pivotal/santas-workshop
tools/test-target/test-target.sh reset cpage-pivotal/santas-workshop-ng

# A new repository in a baseline state, issues numbered #1–#8 as in the original
tools/test-target/test-target.sh mirror OWNER/REPO --target santas-workshop-ng [--private]
```

The target follows from the repository's `baseline` tag or its name, so `--target` is only needed for a new mirror, or a repository neither of those identifies. If they disagree, the script refuses rather than force-push the wrong app.

Both commands are idempotent. They need `gh` signed in with rights to push and to manage issues, and `git`.

To change a baseline: commit to the repository, move its `baseline` tag there and push both, then refresh the bundle (`git bundle create <path to sdlc-agent>/tools/test-target/<target>/baseline.bundle baseline` in that clone) and, if the issues changed, the files in `issues/`.
