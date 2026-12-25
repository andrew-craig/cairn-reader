# LEARNINGS

Corrections worth remembering, captured as they happen. Newest first.

## 2026-11-20 — Removing an identifier also removes everything that only made sense through it

**What happened:** removing the old tracker IDs (`task_cab7` and the like) was checked with a
grep for the full ID pattern, which came back clean. Review still found leftovers: bare
fragments (`cab7`, `epic 6e4d`) the pattern could not match, and references such as
"(decision 8)" or "item B" that pointed at lists inside the deleted tasks. With the ID gone,
those had no referent.

**How to apply:** when removing an identifier, also search for its short forms, and for
anything that could only be resolved by following it (numbered decisions, review items,
"see X"). Rewrite each to say what it meant, or drop it if the sentence already does.

## 2026-09-23 — A root-cause diagnosis is only as good as the execution environment it assumes (PR #406)

**What happened:** PR #406 asserted, as a confirmed root cause, that the
`selfhost-compose-smoke` CI job collided with the real self-hosted deployment's Docker
volume on the same physical server — same pinned Compose project name, CI's
`DB_PASSWORD` override not matching the already-initialized Postgres role — producing
a `password authentication failed for user cairn` incident and app crash loop on
2026-09-20. The task's own author wrote this up as "root-caused" and shipped it. It
shipped wrong: `.github/workflows/docker-test.yml` (since renamed `selfhost-compose-smoke.yml`) sets `runs-on: ubuntu-latest` on
every job, including this one — a GitHub-hosted, ephemeral, single-tenant VM that
cannot share a Docker daemon, network, or volume namespace with the physical server.
The collision mechanism described was never possible given how the job is configured.
An automated review bot (magpie) caught it on the PR; a human re-checked `runs-on`
directly in the workflow file and confirmed the bot was right.

**Why it happened:** the diagnosis was built entirely from symptom-side evidence — the
error message, the shared project name in the compose file, the timing — without ever
checking the one fact that determined whether the mechanism was physically possible:
where the job actually executes. A pinned Compose project name is real evidence of a
*latent hazard*; it is not evidence that the hazard fired in this specific incident,
and nothing in the symptoms distinguished those two claims.

**How to apply:** before writing up a root-cause diagnosis — especially one that
explains away a real production incident — check the actual execution environment the
mechanism depends on (`runs-on`, network topology, which host/process really touched
the resource) before treating it as fact, not after. "This mechanism is plausible and
explains the symptoms" is not the same claim as "this mechanism is what happened," and
only the second belongs in a task's "root-caused" line or a PR's summary. When the
distinguishing fact is one `grep` away (here, `runs-on: ubuntu-latest`, present on
every job in the same file), not checking it before asserting the diagnosis as
confirmed is the actual error — the keep-worthy code fix was never in question, only
the story wrapped around it.

## 2026-09-20 — A sixth instance of "fixing the throw site doesn't fix the catch site"

**What happened:** `outbox.ts`'s `sendRow` and `articleMutations.ts`'s
`withOutboxOnNetworkError` both catch the same `HttpError`/`NetworkError` types thrown
by `ReadService.updateUserContent`/`deleteUserContent`, but classified an identical
`HttpError(5xx)` oppositely — `sendRow` treated it as transient (halt, keep the row,
retry next drain), `withOutboxOnNetworkError` treated it as definitive (rethrow,
nothing queued). Online, a live 503 on archive meant `ArticleStore.remove()` had
already run, the DELETE was rethrown, and no outbox row existed to freeze the value
against the next sync — the one case the outbox was built for that it never saw. Same
bug class as the 2026-09-12 entry below: the error type was
already correct at both throw sites, but the two catch sites carried independently
drifted assumptions about what it meant.

**Fix:** extracted the classification into one exported predicate
(`outbox.ts`'s `isRetryable`) used by both `sendRow` and (renamed)
`withOutboxOnRetryableError`, instead of leaving each module free to redefine
"retryable" on its own. Investigated rather than assumed the 401 case: `fetchWithAuth`
already retries once internally, and a persistent failure there surfaces as a plain
`Error('Session expired...')`, not an `HttpError(401)` — so `HttpError(401)` cannot
currently reach either catch site from a real `ReadService` call. Kept 401 in the
shared predicate anyway (defensive, matches `sendRow`'s existing documented
contract) rather than special-casing it out, since the point of a shared predicate is
one classification, not two call sites each carrying their own carve-out.

**How to apply:** when two call sites downstream of the same well-typed error branch
on it independently, that's latent drift waiting to happen — extract one predicate
function they both call, don't let each decide "retryable" for itself. And when a
task says "confirm this case rather than assuming symmetry," actually trace the
throw path (here, into `fetchWithAuth`) instead of pattern-matching the other
module's handling onto it.

## 2026-09-14 — A task's status field is a claim about the tree, not evidence of it

**What happened:** a backlog sweep found all five `in_progress` tasks were already
merged to `main` — including **a P0 auth outage fix (JWT key refresh), stranded for five weeks**.
The board said five things were mid-flight; the tree said all five were done. Every
suggestion built on that board would have been wrong.

Two distinct causes, and the P0's is the instructive one:

- **The P0 fix** was implemented under an explicit "do not push, do not open a PR — the
  coordinator is handling it" instruction. The handoff happened, but the code landed
  inside `bbcad8f` (#346), *"Tag services/users integration tests with `//go:build
  integration`"*. Nothing in that title mentions JWT keys, so no log scan, changelog
  read, or PR-title search would ever surface it. The task could only be closed by
  someone who went looking for `pkg/auth/key_refresher.go` directly.
- **The other four** merged under their own honest titles and simply never got
  closed.

**How to apply:** when a task claims `in_progress`, verify it against the working tree
before acting on it or reporting it — `ls` the file it was supposed to add, `grep` for
the symbol it was supposed to wire in. Checking that the artifact *exists* is not
enough either: `pkg/auth/key_refresher.go` existing proves a file landed, while
`grep -rn NewKeyRefresher --include=*.go` proves it is wired into all three services
rather than sitting there uncalled. Prefer the grep that would fail if the work were
half-done.

**And the upstream fix:** when a PR carries commits outside what its title describes,
name them in the PR body. A stacked or piggy-backed change that lands under an
unrelated title is invisible to everyone who was not in the room, and the task tracking
it goes stale silently — for five weeks, in the case of a P0. This is the same family
as the stacked-PR entry below: **branch topology that diverges from the PR's stated
subject is how work gets lost, in both directions** — the auth consolidation's first attempt
was lost by being orphaned, the P0 fix by being carried.

**Recurred 2026-09-23:** five more tasks had merged with a `## Review` section written but `status: open` — each PR
filled in the review and stopped one command short. The top four slots of the ready queue
were finished work. **Set the Linear issue to Done in the PR that lands the work**, alongside
the Review section; a separate housekeeping pass is the fallback, not the process.

## 2026-09-12 — The canonical error type ends the bug class only where it's actually consumed

**Correction:** The 2026-09-07 entry below tallied four windows where an unwrapped
fetch rejection could clear valid tokens or log a user out, and named the
lint rule (fail CI on a raw `fetch`) the fix — "not more review." That closed the
*construction* side: every fetch in `auth.ts` now produces a well-typed
`NetworkError`/`HttpError`. Two more instances turned up anyway, both on the
*consumption* side of those same types.

Offline login: `LoginScreen.handleGetStarted` wraps `AuthService.loginWithDevice()` in
a bare `catch {}` that falls through to `registerWithDevice()` — correct for "this
device isn't registered yet," wrong for "I couldn't reach the server." Offline, the
first call already threw a well-formed `NetworkError` (the fetch-wrapping change had wrapped
`loginWithDevice` itself), but the bare catch swallowed it and made a second,
equally doomed request before alerting.

Typed HTTP errors: the same four auth entry points threw a plain `Error` on any
`!response.ok`, so a 5xx was indistinguishable *by type* from the one status — 401 —
that actually means "register this device." The first scope decision picked
`status >= 500` as the "unreachable-ish" threshold; a follow-up pass against the
backend source (`auth_service.go`, `errors.go`) found that was still wrong; 403
(hybrid account conflict) and 429 (rate limit / lockout) are not credential
rejections either, and a round-number threshold was never going to match the
backend's actual contract. The fix that stuck came from enumerating exactly which
statuses `LoginMobile` returns and what each means — the same way
`doRefreshAccessToken` already handles 401/403 for the refresh endpoint, in the
same file.

**Why it happened:** `NetworkError`/`HttpError` existing, and being thrown
correctly, is necessary but not sufficient. Every site that *branches* on the
result — a register fallback, a retry, a user-facing message — carries its own
separate assumption about which outcomes mean what, and fixing the type at the
throw site does not automatically correct that assumption at the catch site. Six
instances now, across two different bugs (a swallowed error, and an error typed but
misclassified by threshold), and the last two both happened in code that already
had the right error type available to it.

**How to apply:** Fixing where an error is *thrown* does not fix where it is
*handled*. After introducing or correcting a status-carrying error type,
separately audit every `catch` that branches on the outcome — not "does it
compile against the new type" but "does this fallback/retry only fire for the
outcome it was actually designed for." And when that branch is a status-code
threshold, don't estimate one that sounds right (`>= 500`, "surely not a client
problem") — read the actual handler on the other end of the call and enumerate the
statuses it can return, the way this same file's `doRefreshAccessToken` already
modeled for this exact endpoint family.

## 2026-09-11 — A swallowed error and a surfaced error are not interchangeable

Scope item 4 said to remove the `.catch(console.error)` swallowing at the six
`ReadArticleDetailScreen` mutation call sites. The implementation did exactly that,
routing them through one facade that writes the store, attempts the network, and
queues only on `NetworkError`. Two of the six broke in review, both for the same
underlying reason: the call sites had been *built around* the swallow, and removing
it changed control flow they depended on.

`handleToggleFavorite` already had a rollback in its outer catch that, before this
change, was unreachable for backend failures — the inner catch ate them. Making the
error propagate armed that rollback for the first time, and it rolled back only the
UI. The store write had already happened inside the facade, so the action menu and
BookmarksScreen (`listFavorites()`) disagreed until the next list sync.

`handleArchive` had a comment explaining that the backend DELETE ran unawaited so a
slow network could not block navigation. Awaiting the facade to let the error reach
the existing `Alert` quietly reverted that decision, freezing the archive button with
no spinner on a slow-but-online connection.

**Why it happened:** "stop swallowing the error" reads like a local change to one
line. It isn't — it hands a live exception to a handler that has never run. Both
handlers were written when that path was dead, so neither was correct for it.

**How to apply:** When you make a previously-swallowed error propagate, read the
handler that will now receive it and ask what it does to state the failing call
already mutated — an optimistic-UI rollback that doesn't also roll back the store is
half a rollback. And when a call site carries a comment justifying *not* awaiting
something, satisfying a new requirement by awaiting it is reverting a decision, not
implementing one: find the shape that does both. Here, navigating first and alerting
from the `.catch` surfaced the error without blocking — the two goals were never
actually in conflict.

## 2026-09-07 — `instanceof` in a catch block is a bet about a runtime you don't control

**Correction:** `fetchOrNetworkError` classified an aborted request with
`error instanceof Error && error.name === 'AbortError'`. A `DOMException` — what
the fetch spec says an abort rejects with — **does not extend `Error`**. Where the
runtime supplies a native one, the guard misses and the raw error reaches the
401-retry's catch-all, which calls `clearTokens()`. A timeout logs the user out.

The test could not have caught it: it built the abort as a plain `Error` with
`.name` assigned. That is the *polyfilled* shape, so the test and the code shared
one assumption and agreed with each other.

**The part worth keeping.** Asked to observe rather than assume, the implementer
found bare Node 24 says `instanceof Error` is `true` and `jest-expo` says `false`.
Neither is the device, where it depends on whether Hermes has a native
`DOMException` or `whatwg-fetch` installs its polyfill — and the polyfill sets
`prototype = Object.create(Error.prototype)`, so it is `true` there and `false`
with a native one. Three environments, two answers, and the one that ships is the
one nobody can run locally.

**How to apply:** when catching an error you did not construct, branch on a
*property* (`name`, a `code`), not on a constructor. `instanceof` across a host
boundary asserts a prototype chain the platform is free to change between
runtimes, and TypeScript will type-check the narrowing happily because it
describes the same shape either way. `TypeError` and `NetworkError` are fine —
one is a real `Error` subclass everywhere, the other you built yourself.

And when a test constructs the error it is testing, it is testing your idea of
the error. Make the test assert the property that makes the case interesting —
here, `expect(abortError).not.toBeInstanceOf(Error)` — so that if the environment
shifts, it fails loudly instead of quietly ceasing to test anything.

**Tally, because it is the point:** this is the fourth window in which an
unconverted fetch rejection could clear valid tokens (refresh fetch in the
offline-logout fix, primary fetch and 401-retry fetch in the AbortError fix, now the abort *shape* on the retry).
Each was found by a different reviewer, none by a test written beforehand. The
fix is not more review — it is the raw-`fetch` lint rule, which makes the next
unwrapped `fetch` fail CI.

## 2026-09-06 — Replacing a module inherits its callers' assumptions about how it fails

**Correction:** `ArticleStore` replaced `StorageService`'s article caches. The old
read methods wrapped their bodies in try/catch and returned `null` or `[]`, so
they could never reject. The new ones propagated. Nothing in the type signatures
changed — both return `Promise<Article[]>` — so the swap looked clean and
type-checked, and both the implementer and the reviewer missed it.

The screens were written against the old contract. `ReadScreen` and
`BookmarksScreen` called the network refresh *inside* the store read's `.then()`,
which was safe when the read could not reject and became a permanent loading
spinner when it could. A PR review caught it; the tests did not, because every
test mocked the resolved path.

**A compounding error of my own:** my review of the same PR noted that `getDb()`
caches a rejected promise forever, and filed it as "low severity, noted rather
than fixed". Judged alone, that was defensible. Chained to the missing `.catch`,
it turned a transient database failure into a permanently stuck screen. I assessed
the gap in isolation instead of tracing it into its callers — which is the same
mistake as the first entry in this file, in a different costume.

**How to apply:** when replacing a module, diff the *failure* behaviour, not just
the signatures. For every method, ask what the old one did on error — throw,
return a default, log and continue — and confirm each caller still behaves the
same way under the new one. Type signatures do not encode rejection behaviour, so
the compiler will not help.

And when you note a gap as low severity, name the caller that makes it low
severity. If you cannot, you have not finished assessing it.

**On the fix:** the reviewer suggested `.catch()` at each of the three call sites.
Fixing the store's contract instead — reads degrade to "nothing cached" and log;
writes still propagate — meant no screen needed editing at all. That "the callers
need no change" outcome is a good signal that a fix landed at the right layer.
Per-call-site handling of a cross-cutting failure mode is how you get a bug that
recurs three times before anyone names it.

## 2026-09-06 — Adding a throwing call to an existing try block silently widens its blast radius

**Correction:** The same defect was caught twice in one feature, by two different
reviewers, in two different files.

First, in PR #381: `AuthContext.checkAuthStatus`'s new `NetworkError`
branch called `AuthService.getUser()` — which does `JSON.parse` on persisted data
and can throw on corrupt storage — inside the catch handler, unguarded.

Then, in the mobile local cache work: `AuthContext.logout` added `await ArticleStore.clear()`
between `AuthService.logout()` and `setUser(null)`, inside a try whose catch
rethrows and never reaches `setUser(null)`. A SQLite failure would wipe the tokens
but leave the context reporting the user as authenticated — the app keeps
rendering while every request 401s — and leave the articles on disk, so on a
shared device the next user would see the previous user's articles.

**Why it happens:** a try block reads as "this is the error handling, so my new
call is covered." The opposite is true. Existing catch/finally logic was written
against the set of failures the *original* statements could produce. Dropping a
new call in — especially one that does I/O — hands that handler a failure mode it
was never designed for, and any statement *after* the new call silently becomes
conditional on the new call succeeding.

**How to apply:** when adding a call inside an existing try, ask two questions
before anything else. What can this new call throw? And what statements after it
stop running if it does? If the answer to the second is "something that must
always happen" — clearing auth state, releasing a lock, navigating away — then the
new call must not be able to alter the existing control flow:

```js
await ArticleStore.clear().catch((err) =>
  console.error('Failed to clear local articles on logout:', err),
);
```

The added call still runs and still reports failure, but the pre-existing
behaviour stays byte-for-byte what it was. Prefer this to restructuring the
handler, which quietly changes behaviour the task never asked you to touch.

**Process note:** both instances were caught by review, not by tests — the failure
needs the new call to throw, which no existing test provoked. Both fixes shipped
with a test that forces the rejection. That test is cheap and is the thing that
stops a third occurrence.

## 2026-09-06 — "Keep the tokens" was not the same as "keep the user logged in"

**Correction:** The task, and then my own scope clarification on it, both stopped
short of the change that actually fixed the user-visible bug.

The task described the offline-logout bug as living in one function,
`doRefreshAccessToken`, which called `clearTokens()` on any error. Reviewing it, I
found the failure actually propagated through three functions and re-scoped the
task to cover `ensureValidToken` (which collapsed "server rejected" and "server
unreachable" into a single `false`) and `fetchWithAuth` (which converted both into
the load-bearing string `'Session expired. Please log in again.'`).

That was still wrong. There was a fourth layer:
`AuthContext.checkAuthStatus` catches every error from `ensureValidToken` and calls
`setUser(null)` — "On error, clear auth state to force re-login." Making
`ensureValidToken` throw a `NetworkError` simply routed the offline case into that
generic catch. The tokens survived on disk and the user was still shown the login
screen. Three of the four layers fixed, and the symptom was completely unchanged.

**Why it happened:** I traced the chain outward from the reported function until the
tokens were safe, and stopped there. But the bug was defined in terms of the tokens
("clears tokens on any error"), not in terms of what the user sees. Preserved state
that nothing reads is not a fix.

**How to apply:** When re-scoping a bug, trace to the *user-visible symptom*, not to
the state the ticket happens to name. Then check what consumes the new behaviour —
here, making a function throw where it previously never threw pushed the failure
into a pre-existing catch-all one level up. Widening an error's blast radius is a
change to every handler above it; enumerate the callers before assuming the fix
terminates.

**Process note that worked:** requiring the implementer to prove each new test fails
against the old code, and re-running that proof myself, is what would have exposed
this had I missed it a second time — the AuthContext test fails on the old code for
a different reason than the service tests do.

---

## A stacked PR whose base is never repointed merges into nothing (2026-09-13)

**What happened:** the auth consolidation onto `@cairn/shared` was implemented once, in PR #365, and lost. #365 was
stacked on #364 with `base: tier4/mobile-fetchwithauth` and a note saying "base will
move to `main` once #364 merges". #364 squash-merged into `main` at 08:17:39, which
deleted the branch's history from main's perspective; #365 merged 70 seconds later
into `tier4/mobile-fetchwithauth` — a branch that no longer led anywhere. GitHub
reports #365 as MERGED. Its content reached no other ref, and the work sat orphaned
for two weeks while main independently re-fixed part of it.

**Why it happened:** "merged" was read as "landed". For a stacked PR those are
different claims, and the difference is invisible in the PR list — the merge badge
looks identical whether the base was `main` or a branch that has since been squashed
away.

**How to apply:** For any stacked PR, verify the *base* at merge time, not just the
merge badge: `git merge-base --is-ancestor <merge-sha> origin/main` is the only
question that matters. When the parent PR squash-merges, the child's base branch
ceases to exist meaningfully — repoint the child to `main` before merging it, or
expect to lose it. When picking up an old branch, check ancestry before trusting
either the PR state or the branch name.

**Corollary that cost real work here:** by the time the orphan was found, main had
fixed the mobile half of the same bug with a better model (`NetworkError` +
`fetchOrNetworkError`) than the orphan's own
`RefreshRejectedError`/`RefreshNetworkError`. Rebasing the orphan would have
regressed main. An orphaned branch's *design* can be worth harvesting long after its
*diff* has become a liability — read it, don't rebase it.

## Committing from a working tree another session is also editing

**What happened:** partway through the auth consolidation a `git diff HEAD` showed 41 lines of a
`countUserContents` method, a Go handler, an openapi block and a new shared type that
I had not written. A concurrent interactive session was working in the same checkout.

**How to apply:** `git status` at the start of a task is a snapshot, not a lease. When
a diff contains something you cannot account for, stop and find out who wrote it
before staging anything — do not assume it is yours or stale. Stage explicit paths,
never `git add -A`. For a file holding both your change and theirs, rebuild it from
`HEAD`, re-apply only your edit, `git add` it, then restore their version to the
working tree so their work survives as an unstaged change.

## iOS tests: never block the URL loading thread in a stub

**What happened:** on PR #468 (iOS tasks 10–12), unrelated tests timed out at random and
took 70–86 s each. `StubURLProtocol` called each handler synchronously in
`startLoading`, on the URL loading thread that every `URLSession` in the process shares.
Tests that hold a request (polling `Thread.sleep` in the handler) stalled every other
test's requests. Raising the `eventually` timeout only hid it.

**How to apply:** stub handlers run on their own queue, while the `URLProtocolClient`
callbacks go back to the loading thread's run loop (both now done in `StubURLProtocol`;
calling the client from another thread sometimes lost the response and the request timed
out). When parallel tests time out together with inflated durations, look
for shared, blocked infrastructure before raising timeouts. Two related lessons from
the same PR: the app builds with `MemberImportVisibility`, so iterating a GRDB
`AsyncValueObservation` needs `import GRDB` in that file; and a test that asserts
"nothing happened yet" inside a time window needs a window far wider than the runner's
scheduling jitter (seconds, not 300 ms).

## Android WebView: dark mode does not reach the page before Android 13

**What happened:** the native Android reader (AND-105) relied on
`@media (prefers-color-scheme: dark)`, as iOS does. All unit tests passed, but on an
Android 11 emulator article pages stayed light in dark mode: a WebView on Android 10 to
12 never matches that query.

**How to apply:** write the current theme's colours into the page (`ReaderTemplate.html`)
instead of letting CSS choose. More generally, Robolectric does not render a WebView, so
check a change to the reader page on an emulator or device, in both themes.
