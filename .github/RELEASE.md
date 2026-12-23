# Preparing a release

The `Prepare release PR` workflow (`.github/workflows/prepare-release.yml`)
automates the "Prepare for X.Y.Z release" commit and the release PR that
maintainers used to write by hand.

## How a release works now

1. Create the release branch from `master` and merge feature/bug-fix PRs into
   it as usual:
   ```
   git checkout master && git pull
   git checkout -b release/6.3.3
   git push -u origin release/6.3.3
   ```
2. When the branch is ready to ship, go to **Actions → Prepare release PR →
   Run workflow** and fill in:
   - `release_branch`: `release/6.3.3`
   - `dry_run`: leave unchecked for a real run; check it for a preview.
3. The workflow will:
   - Bump `VERSION`, `gradle.properties` (VERSION_NAME), and `build.gradle`
     (subprojects' `version` field) to the version in the branch name.
     The Kotlin `BuildConfig.TRACKER_LABEL` follows automatically at build
     time.
   - Generate the new `CHANGELOG` entry from the commits on the branch and
     prepend it.
   - Commit everything as `Prepare for X.Y.Z release` and push to the release
     branch.
   - Generate the PR body, grouped under
     `**New features:** / **Improvements:** / **Bug fixes:**`, with
     `thanks to @user` attribution for external contributors only.
   - Open (or update) a PR titled `Release/X.Y.Z` against `master`.
4. Review the PR. Edit the CHANGELOG entry or PR body in place if needed.
   Merging the PR and tagging `X.Y.Z` on `master` triggers `deploy.yml`.
5. `deploy.yml` checks that the tag matches `VERSION`, builds the unsigned
   files and then waits for approval. A member of the `signals` team other
   than the person who pushed the tag approves it under **Actions → Deploy →
   Review deployments**.

   Before approving, open the tag's commit on GitHub and check that it is on
   `master` and is the merged release PR. Don't rely on the run summary alone,
   because it is written by the workflow in the tagged commit.
6. After approval the workflow signs the files, uploads them to Maven Central,
   waits for validation, publishes them and creates the GitHub release.
   Nothing is public before validation passes.

## Rehearsing a release

A version ending in `-rehearsal.N` goes through the same build, approval,
signing and validation, but the upload is then dropped and no GitHub release
is created. Use it after changing `deploy.yml` or the publishing credentials:

```bash
git checkout -b rehearsal/6.6.3
version=6.6.3-rehearsal.1
echo "$version" > VERSION
perl -pi -e "s/^VERSION_NAME=.*/VERSION_NAME=$version/" gradle.properties
perl -pi -e "s/^(\s*version = ).*/\${1}'$version'/" build.gradle
git commit -am "Rehearse $version" && git tag "$version"
git push origin "$version"
```

## Re-running on the same branch

If you push a small fix to the release branch after the workflow ran, re-run
the workflow. It detects that `HEAD` is already a `Prepare for X.Y.Z release`
commit and skips the bump and changelog step — it only refreshes the PR body.

If you need the bump or CHANGELOG re-done from scratch, drop the prepare
commit locally (`git reset --hard HEAD~1 && git push --force-with-lease`) and
re-run the workflow.

## Dry-run mode

`dry_run: true` runs everything up to (but not including) the push and the PR
write. The full `git diff` and the generated PR body are printed to the
workflow log. Use this the first time you exercise the workflow on a real
release branch.

## Inputs that will make the workflow fail loudly

- A `release_branch` that doesn't match `release/X.Y.Z`.
- A `release_branch` that doesn't exist on origin.
- A previous release tag that can't be found on `master` (the workflow needs
  one to compute the commit list).

## Requirements

- A `release` environment with required reviewers, limited to `*.*.*` tags,
  holding `SONA_USER`, `SONA_PASS`, `SONA_PGP_SECRET` and
  `SONA_PGP_PASSPHRASE`. Keep them out of the repository secrets, so that they
  are only available after approval.
- `GITHUB_TOKEN` (provided automatically) needs `contents: write` and
  `pull-requests: write`, which the workflow declares.
