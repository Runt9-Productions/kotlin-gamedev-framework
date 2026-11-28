# Claude Instructions: kgdfw

## What kgdfw is

kgdfw (the Kotlin Game Development FrameWork) is a hand-written framework on LibGDX and KTX with a single maintainer,
consumed by other projects. It has **no published documentation, no Stack Overflow answers and effectively no
training data**, so anything not written down gets guessed at, confidently, with nothing to contradict the guess.
Read the source or the knowledge base, or ask.

## Owner rules

- The framework is solely owned and maintained by the owner of the projects that consume it. It is not off-limits:
  changes and improvements are welcome, and it is easy to test and release.
- **The repository is public.** Nothing names a consuming project, cites a consumer's ticket or holds a machine path:
  not code, comments, tests, knowledge base notes, commit messages or pull request text. A consumer's tracker may be
  private, and its ids mean nothing here.
- **A merge into `master` is a release**, so every pull request that changes published code bumps `version` in
  `gradle.properties`. The `version` job in `.github/workflows/pr.yml` fails one that does not.
- **Never work in the main checkout.** A consumer's local composite build compiles kgdfw from it, so a branch switch
  or an edit there changes what that consumer builds. Each change gets its own worktree
  (`.claude/development-profile.md`, section 3).

## Where to read first

- **`.claude/reference/` is a knowledge base: agent-first reference material, relevance-triggered.** Check it before
  reading code on a topic it covers, and expect it to tell you which code to read and what is surprising about it.
  **Absence from the knowledge base is never evidence about the code**: it means nobody has needed that yet, so read
  the source. **A `[fact]` is something read in a source or measured in this run**, never a search result, a design
  doc or memory; a note that breaks this comes out confident, well formatted and false. Load the `reference-kb` skill
  before any knowledge base work; it and `.claude/reference/README.md` hold the format, this repository's
  conventions and the validator. Search it with the basic-memory MCP server's `search_notes`, which matches meaning
  rather than words, with `project` pinned to this repository's knowledge base (`list_memory_projects` names it).
  Never search all projects from here: a consumer's notes describe its own usage, and their text must not reach this
  public repository.
- **How work runs:** `.claude/development-profile.md` (the `develop` skill's settings for this repository),
  `.claude/code-review-profile.md` and `.claude/test-review-profile.md`.

The note to read before each area. Paths are under `.claude/reference/`.

| Area | Read |
|---|---|
| Interceptors, hooks, contexts, holders | `domains/interception/overview.md` |
| EventBus, the named single-thread contexts, `GameStateService` | `domains/event-and-state/overview.md` |
| `ViewModel.Binding`, `Updatable`, the binding helpers | `domains/view-binding/overview.md` |
| The seeded randomizer: `rngCounter` must count generator steps, and an intact round-trip proves nothing | `domains/seeded-randomizer/overview.md` |
| Log calls in hot paths, swapping the sink, capturing output in a test | `domains/logging/overview.md` |
| The `api` module: controllers, the screen registry, the render-thread hop | `domains/api-harness/overview.md` |
| Running without a display: no LibGDX `Application` is not the same as headless | `domains/headless/overview.md` |
| Publishing, versions, `publishing { }` and the workflows | `domains/build-and-release/overview.md` |

## Traps that fail silently

These are the framework's costliest surprises. Each fails with no compile error, no exception and no log line. Read
the note named before changing any of them.

- **`canIntercept` is exact runtime class equality** (`context::class == T::class`). Declare a supertype as the
  lambda's `ctx:` parameter and the interceptor registers cleanly and never fires. Registration bypasses the type
  system with an unchecked cast, so `canIntercept` is the only guard. (`domains/interception/overview.md`)
- **EventBus dispatch is exact runtime class too** (`eventHandlers[event::class]`). A handler for a base type never
  fires for a subclass. (`domains/event-and-state/overview.md`)
- **Handler and interceptor collections do not deduplicate.** Handlers live in a `MutableList` and interceptors in a
  `MutableSet` of anonymous objects with identity equality. Registering the same logical thing twice adds a second
  copy, and one unregister removes one copy. (`domains/event-and-state/overview.md`)
- **`enqueueEvent` is not synchronous.** It hands the event to the Event-Thread's queue and returns; dispatch happens
  later. (`domains/event-and-state/overview.md`)
- **`GameStateService.save` silently does nothing** when the state compares equal to the cached one and
  `forceUpdate` is false, and the update event sits inside the same guard, so a skipped save fires no event either.
  Whether a mutation is seen depends entirely on the consumer's `equals`: a mutable object with identity-like
  equality is invisible here and its write is dropped. (`domains/event-and-state/overview.md`)
- **`GameStateService.load` returns a clone**, not the cached instance. What survives a mutation without a save is
  whatever the consumer's `clone()` left shallow. (`domains/event-and-state/overview.md`)
- **`GameStateService.peek {}` hands its selector the live cache**, not a clone. A mutation inside it lands in the
  cache with no save and no update event, and nothing enforces read-only. (`domains/event-and-state/overview.md`)
- **`update {}` is synchronous; `updateAsync {}` dispatches to the Service-Thread.**
  (`domains/event-and-state/overview.md`)
- **`ViewModel.Binding.set` returns early when `value == currentValue`**, before notifying anything. A binding set to
  an equal value updates nothing: the same dependency on the consumer's `equals` as `save`.
  (`domains/view-binding/overview.md`)
- **Reading a binding inside an `Updatable` subscribes to it.** `someBinding()` in an updater block both registers
  and reads, so subscription is a side effect of what looks like a getter. (`domains/view-binding/overview.md`)

## Modules

The authoritative list is `settings.gradle.kts`'s `include(...)` line, plus `buildSrc`.

1. buildSrc: the shared Gradle plugin `kgdfw-common-plugin`, home of the `TEST-SUMMARY` listener.
2. core: the framework, published as `com.runt9.kgdfw:core`, with test fixtures that consumers' tests use.
3. api: the development HTTP harness that lets an agent drive and observe a running game, published as
   `com.runt9.kgdfw:api`.

## Release and consumption

- Consumers pin kgdfw by version from **GitHub Packages**. A change here is not live in a consumer until it is
  released (merged into `master` with a version bump) and the consumer's pin is bumped to it. A consumer iterates
  locally with `-PuseLocalKgdfw=true`, which composite-builds this checkout in place of the published artifact.
- `.github/workflows/publish.yml` publishes the version in `gradle.properties` on every push to `master` that is not
  tagged yet, then tags it. **The packages API showing a version is not proof the publish finished**: the version
  appears with the first file uploaded, so anything consuming a fresh release waits on the workflow run.
  (`domains/build-and-release/overview.md`)
- **Never publish through JitPack.** Its re-hosting corrupts Gradle Module Metadata: it strips the classifier from
  every variant's file reference, so the test-fixtures variant points at the main jar and test fixtures cannot be
  consumed at all. (`domains/build-and-release/overview.md`)

## The split with consuming projects

**This knowledge base owns the mechanism; a consumer's knowledge base owns its usage.** What `canIntercept` compares
belongs here; which of a game's effects got it wrong belongs in that game's knowledge base, which links in rather than
restating. **The edge runs one way: a consumer links in, and this repository never links out**, by `[[wikilink]]` or
by path. A fact that can only be justified by pointing at one downstream repository is usage, and belongs there.

## Build, test and verify

- **Run tests with Gradle, `./gradlew <task> --console=plain`, never an IntelliJ run configuration.** Kotest declares
  its tests at runtime, so a package-scoped run configuration finds zero specs and reports PASSED. The tests need no
  display.
- **Read the `TEST-SUMMARY <task> <result> total= passed= failed= skipped=` line for every module** (`:core:test`,
  `:api:test`). Gradle prints counts only on failure, so a green run otherwise says nothing about how much ran.
- **`--rerun` forces only the task it follows past UP-TO-DATE**, so at the end of a multi-task invocation it reaches
  the last task alone. An UP-TO-DATE test task runs no tests and prints no `TEST-SUMMARY` line, and the build still
  says BUILD SUCCESSFUL. Put the flag on every task or run one task per
  invocation, and confirm each module printed its own summary.
- **Read command output, don't just check whether it succeeded.** A test task prints BUILD SUCCESSFUL when it
  discovers zero tests. Read the counts, the assertion text, the rendered test names and the warnings above the
  summary line. Failure detail is in `<module>/build/test-results/test/TEST-*.xml`.
- **Before claiming a change is verified, present the method**: which tests cover it, and which checks need a running
  game. The tests here cannot show rendering, input, or how a consumer behaves until it has built against the change.

## Code navigation (kotlin-lsp)

Measured against JetBrains kotlin-lsp v271.3588.0 from a session started in this repository, with a regex search as
ground truth. Re-measure after a kotlin-lsp upgrade past that version. kotlin-lsp builds stop starting about 40 days
after release, so an LSP call that crashes with exit code 7 means the installed build has expired.

- **"Who calls this" is `findReferences` at the declaration.** It was complete on every probe: across modules, into
  test fixtures, interface usages, `?.` call sites and KDoc `[links]`. Its count includes the declaration. At a
  base-class method it includes calls that dispatch to overrides, so for "who runs this body" check whether each
  override calls `super`.
- **`incomingCalls` lists callers, not call sites.** It found every caller on every probe, test and test-fixture
  code included, but count call sites with `findReferences`.
- **There is no type-hierarchy operation.** Downward, `goToImplementation` is complete and transitive: it lists
  indirect implementors too. Upward, including supertypes
  in library jars, run `javap -p` on a class file under `<module>/build/classes/kotlin/main/`, or
  `javap -p -cp <jar> <fully.qualified.Name>` for a library hop. It reads the last compile, so build first. Never use
  bytecode for references: inlined `const val`s, `inline fun` call sites and same-class calls do not show up.
- **Cold start answers short, not empty.** For roughly 15 to 90 seconds after the first call, while the Gradle
  import runs, `findReferences` returns only the declaration ("Found 1 reference"). `hover` may already answer in
  full, so a working `hover` does not show the import has finished. A one-reference result in a session's first
  minute or two is not an answer; retry.
