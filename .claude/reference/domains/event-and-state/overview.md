---
title: Events, Async and State
type: note
permalink: event-and-state/overview
tags: [ eventbus, async, state, persistence ]
verified: 2026-12-29
coverage: partial
sources:
  - core/src/main/kotlin/com/runt9/kgdf/event/EventBus.kt
  - core/src/main/kotlin/com/runt9/kgdf/event/EventHandler.kt
  - core/src/main/kotlin/com/runt9/kgdf/async/WorkSource.kt
  - core/src/main/kotlin/com/runt9/kgdf/async/WorkTracker.kt
  - core/src/main/kotlin/com/runt9/kgdf/async/AsyncWorkQueue.kt
  - core/src/main/kotlin/com/runt9/kgdf/async/CombinedWorkSource.kt
  - core/src/main/kotlin/com/runt9/kgdf/service/GameStateService.kt
  - core/src/main/kotlin/com/runt9/kgdf/service/SingleFileSaveStateService.kt
  - core/src/main/kotlin/com/runt9/kgdf/util/ReplaceFile.kt
  - core/src/main/kotlin/com/runt9/kgdf/service/GameService.kt
  - core/src/main/kotlin/com/runt9/kgdf/service/GameServiceRegistry.kt
  - core/src/main/kotlin/com/runt9/kgdf/service/GameInitializer.kt
  - core/src/main/kotlin/com/runt9/kgdf/service/ServiceAsync.kt
  - core/src/main/kotlin/com/runt9/kgdf/async/AsyncFactory.kt
  - core/src/testFixtures/kotlin/com/runt9/kgdf/testsupport/TestAsyncFactory.kt
  - core/src/test/kotlin/com/runt9/kgdf/async/AsyncWorkQueueTest.kt
  - core/src/test/kotlin/com/runt9/kgdf/service/GameStateServiceTest.kt
  - core/src/test/kotlin/com/runt9/kgdf/service/SingleFileSaveStateServiceTest.kt
  - core/src/test/kotlin/com/runt9/kgdf/util/ReplaceFileTest.kt
---

# Events, Async and State

> **Scope.** `EventBus`, `EventHandler`, `WorkSource`, `WorkTracker`, `AsyncWorkQueue`, `CombinedWorkSource`, `GameStateService`, `GameService`, `GameServiceRegistry`, `GameInitializer`, `ServiceAsync` and `AsyncFactory` were read in full. Not covered: the disk format `SingleFileSaveStateService` writes, `Event`/`GameEvents`, and how any consuming project names or uses its own additional threads. The 2026-12-29 pass read `SingleFileSaveStateService`, `ReplaceFile.kt`, `GameStateService`, `GameStateServiceTest`, `SingleFileSaveStateServiceTest` and `ReplaceFileTest` in full and re-checked the GameStateService section; every other section is carried forward unverified. The 2026-10-03 pass re-read only `GameStateService` and its new test `GameStateServiceTest`. The 2026-09-02 pass re-read only `GameStateService`, `AsyncFactory`, `TestAsyncFactory` and `AsyncWorkQueueTest`; everything in the EventBus, work-tracking and GameService-lifecycle sections is carried forward from the 2026-08-15 pass unverified.

Four coupled concerns: how events are dispatched, how outstanding work is counted so a caller can tell when things have settled, which named thread work lands on, and how game state is loaded, mutated and persisted. Read this before writing an event handler, before implementing `WorkSource` on anything, before choosing between `load`, `peek`, `update` and `updateAsync`, and before assuming a `save` actually wrote anything.

## Observations

### EventBus

- [invariant] Dispatch matches the **exact runtime class**: the loop does `eventHandlers[event::class]`. A handler registered for a base type never fires for a subclass #silent-failure.
- [fact] It is single-threaded and FIFO. The bus composes an `AsyncWorkQueue<Event>` on an `AsyncFactory` context named `Event-Thread`, which receives from one channel sequentially inside one coroutine and calls `dispatch` per event.
- [fact] The channel is **unbounded**, so `enqueueEvent` is non-suspend and never parks its caller. It was rendezvous (capacity 0) until the queue migration, which is why a `Sync` variant existed to launch onto the bus thread rather than suspend.
- [trap] Because one loop invokes handlers sequentially and handlers may suspend (`callSuspend`), a slow handler blocks every event behind it. Head-of-line blocking is structural, not incidental #order-dependent.
- [question] `dispatch` also runs the handlers *for a single event* one after another, and consumers have worked around the resulting lag by moving logic into interceptors or reading state directly in the View rather than via an event. Running one event's handlers concurrently is a genuinely different proposal from running several events concurrently: it keeps the between-events ordering that consumers depend on, and since the migration to `AsyncWorkQueue` it is contained to one function. Unexplored, and two things would decide it: handlers that hop to the rendering thread would re-serialize there anyway, and concurrent handlers mutating shared state is a hazard the sequential design currently rules out.
- [trap] `enqueueEvent` is **not synchronous**, despite being non-suspend and never parking. It hands the event to the queue and returns; handlers run later on the Event-Thread, so state is not settled when it returns #order-dependent.
- [trap] `registerHandler` appends to a `MutableList` with **no deduplication**, and `ClassHandlerMapping` caches one handler instance per annotated function, so re-registering the same object appends the *same instance* again. `unregisterHandler` calls `remove(handler)`, which drops only one occurrence — so N registrations against one unregistration leave N-1 live copies and the event fires N-1 times #silent-failure.
- [invariant] `EventHandler.handle` is `suspend` and `dispatch` awaits it, so a handler's iteration stays outstanding for the whole of whatever it suspends on — including a hop to another thread and back. Anything observing "is the bus busy" therefore transitively observes work a handler dispatched elsewhere, and needs no separate view of that other queue #order-dependent.
- [trap] The same property is why nothing may block a thread waiting for the bus to quiesce while a handler is suspended waiting for *that* thread: the handler occupies the bus and neither side can proceed.
- [fact] Handlers are discovered reflectively from `@HandlesEvent`-annotated member functions. A zero-parameter function takes its event type from the annotation; a one-parameter function takes it from the parameter type.
- [fact] `dispose()` disposes the queue (closing the channel and its context) and clears both handler maps. Enqueuing afterwards is dropped and logged at DEBUG rather than warned about, because at shutdown it is routine and the queue cannot tell that case from a caller holding a disposed bus.
- [fact] `isIdle` and `awaitIdle()` report whether every enqueued event has finished dispatching. `isIdle` is a plain read and safe on the rendering thread; `awaitIdle()` suspends and must never be called from a handler, which would wait on itself.
- [trap] Dispatch is reflective (`KCallable.call`) and never sets `isAccessible`, so a handler declared on a **private class** cannot be invoked. It compiles, registers without complaint, and throws `IllegalCallableAccessException` when its first event arrives.
- [history] Handler invocation is wrapped in a per-handler `try`/`catch` that logs and continues. Before that, an exception escaping any handler cancelled the loop coroutine and **the bus stopped dispatching for the rest of the process** — which presents as the application quietly freezing rather than as an error, and is the shape of several long-standing "had to restart it" reports #silent-failure.
- [invariant] That `catch` rethrows `CancellationException` before catching `Exception`. Swallowing it would break shutdown, since cancellation is how the loop is meant to stop.
- [fact] The logged throwable is unwrapped from `InvocationTargetException` first, because reflective invocation otherwise buries the real fault under reflection frames.

### Work tracking and idle checks

```mermaid
flowchart LR
    subgraph queue["AsyncWorkQueue — the pipe"]
        submit["submit(item)"] --> channel["Channel(UNLIMITED)"]
        channel --> consume["consume loop<br/>one item at a time"]
        consume --> handle["handleItem"]
    end
    subgraph tracker["WorkTracker — the counter"]
        enter["enter()<br/><i>on the SUBMITTING thread</i>"] --> flow["MutableStateFlow&lt;Int&gt;"]
        exit["exit()<br/><i>in the consumer's finally</i>"] --> flow
        flow --> isIdle["isIdle — plain read"]
        flow --> pending["pending — StateFlow"]
    end
    submit -- " 1. count up, before dispatch " --> enter
    handle -- " 3. count down, after handling " --> exit
    handle -. " 2. handling may submit more work —<br/>that enter lands before this exit,<br/>so the count never reaches zero between them " .-> submit
    pending -.-> combined["CombinedWorkSource<br/>combine(N).sum()"]
    isIdle -.-> combined
```

- [invariant] **Count on submit, not on start.** `AsyncWorkQueue.submit` calls `tracker.enter()` on the calling thread before the item reaches the channel. Counting inside the consumer instead leaves a window where `submit` has returned and the count still reads zero — which is exactly when a caller asks whether it is safe to act #order-dependent.
- [invariant] The same rule is what makes a single combined read a fixpoint rather than a quiet period: work that spawns work is counted before its parent's `exit` runs, so the total never touches zero mid-cascade and **no settling delay is needed anywhere**. Every `WorkSource` implementor owes this; one that breaks it produces a false idle no debounce would fix.
- [fact] `WorkSource` is the composition point — `isIdle`, `pending`, `awaitIdle` — implemented by `WorkTracker`, `AsyncWorkQueue` and `EventBus`, and by consumers that hold a tracker of their own. `CombinedWorkSource` composes N of them and is itself one, so composites nest.
- [decision] `WorkSource.pending` is `Flow<Int>`, not `StateFlow<Int>`. `combine` returns a cold flow, and narrowing it would need `stateIn(scope)` — a scope a framework object with no lifecycle should not own. Single-tracker implementors override with the narrower `StateFlow` type, so a direct holder keeps `.value`.
- [trap] `combine()` over **zero** flows completes without ever emitting, so `first { it == 0 }` throws `NoSuchElementException` rather than returning. `CombinedWorkSource.awaitIdle` short-circuits on `isIdle` first, which covers the empty case and also avoids building a channel plus a coroutine per source on every already-settled call #silent-failure.
- [decision] A consuming project subclasses `CombinedWorkSource` naming its own sources rather than constructing it with a vararg. ktx-inject resolves constructor parameters from the container by type and has nothing to resolve a vararg against, and keying on type is what lets two composites over different source sets coexist.
- [decision] `stop()` lets the **in-flight item finish** before the loop exits — `handleItem` runs inside `withContext(NonCancellable)`, so cancellation ends the loop at the next `receive()` rather than mid-handler. A handler that has started has usually already had a side effect, and killing it there loses the work while the `finally { exit() }` still counts it as handled. The case that showed it: a consumer's service whose `stop()` runs on **every exit from a screen** (the screen's `hide` → `GameInitializer.dispose` → `stopAll`), not only at app shutdown, so the old behavior silently dropped whichever item was mid-request, most often the last one enqueued #silent-failure.
- [trap] The cost of that: cancellation is no longer an escape from a stuck handler, so **a handler doing I/O owes itself a timeout**. A handler making requests through Ktor's CIO engine is covered by CIO's defaults (`requestTimeout` 15s, `connectTimeout` 5s), which bounds how long a `NonCancellable` block can outlive the cancel. A handler with no timeout would hang the loop indefinitely.
- [decision] `stop()` cancels the loop and **leaves the count alone**; `dispose()` zeroes it and logs what was lost. Stop means "stop processing", and a restartable stop must keep the count or `start()` resumes against a lie. Dispose must zero it, because a count stuck above zero with no consumer hangs every later `awaitIdle` rather than failing.
- [risk] **Concentration.** The bus, every consumer queue built on it and every idle check now run on the one `AsyncWorkQueue` implementation, so a single missed `exit()` breaks all of them at once — and it surfaces as a hang at someone's timeout rather than as an error, because a count that never reaches zero has nothing to report. This is why the queue is unit-tested in kgdfw directly rather than only through its consumers #silent-failure.
- [trap] The per-item `try`/`catch` in the consume loop means a handler exception can no longer kill the queue, so a stranded count is no longer a symptom worth testing for. Any test asserting a consumer survived has to assert on the *next* item being handled, never on the count returning to zero — the outer `finally` zeroes it on every exit path, so a dead consumer and a healthy one look identical through the counter #silent-failure.

### GameService lifecycle

- [trap] A `GameService` registers itself from its own `init` block (`registry.register(this)`, with a `@Suppress("LeakingThis")`). It is therefore in the registry simply by being constructed — there is no registration call to grep for, and it is registered before its own constructor has finished.
- [fact] `GameServiceRegistry` is a flat `mutableSetOf<GameService>` with `startAll` / `stopAll` / `tickAll(delta)` / `dispose`, each a bare `forEach`. No ordering guarantee between services, and no error isolation: one service throwing from `start` aborts the rest of the loop.
- [fact] `GameService.start()` registers the service's own event handlers then calls `startInternal()`; `stop()` unregisters them then calls `stopInternal()`. `tick(delta)` and `dispose()` default to no-ops.
- [invariant] `startAll` / `stopAll` reach the registry only through `GameInitializer.initialize()` / `.dispose()`, and nothing calls `tickAll` from inside the framework. **The framework never starts or ticks a service on its own** — a consuming project decides when, and a service whose screen never runs that code silently never starts #silent-failure.

### Threads

- [fact] `AsyncFactory.newAsyncContext(name)` returns `newSingleThreadAsyncContext(name)` — every context it hands out is a single thread. It is `open`, so tests can substitute a deterministic scheduler.
- [fact] `ServiceAsync` owns a single thread named `Service-Thread`, exposed as `launchOnServiceThread` (fire and forget) and `onServiceThread` (suspending `withContext`). It is an injected class taking an [AsyncFactory], not an object, so a test can substitute a scheduler and drain it.
- [fact] `TestAsyncFactory` (in `core`'s `testFixtures`) is the substitution point: it overrides `newAsyncContext` to return a `StandardTestDispatcher` bound to the test's `TestCoroutineScheduler`, so every kgdfw context becomes drainable from the test rather than a real thread.
- [trap] `StandardTestDispatcher` does **not** run a coroutine eagerly on launch — the work queues until the scheduler is advanced. A test that submits work and asserts without calling `advanceUntilIdle()` sees nothing happen, and the failure reads as broken production code rather than a missing line in the test #silent-failure.
- [fact] `AsyncWorkQueueTest` uses that gap deliberately in "submit counts the item before the handler has run": it submits, does not advance, and asserts the handler list is still empty. Skipping the advance is a real assertion tool, not only an omission.
- [invariant] The substitution only reaches contexts created through `AsyncFactory`, which is why `AsyncFactory` is the sole caller of `newSingleThreadAsyncContext` in kgdfw. A context constructed directly runs on a real thread no scheduler can drain, and a test seeing stale state afterward is hitting that gap rather than a framework bug #order-dependent.
- [decision] **Finding no callers for `ServiceAsync` or `updateAsync` is expected and is not grounds for deleting them.** Turn-based consumers have nothing to put on a background service thread, because everything they do is reachable from the render loop. Real-time consumers are what it exists for. This has been proposed for deletion once on a zero-callers argument; the answer is no.

### GameStateService

- [trap] `load()` returns `gameState.clone()`, **not** the cached instance. Mutating what `load()` gave you changes nothing until `save()` — except for whatever the consumer's `clone()` leaves shallow, which is visible immediately and permanently.
- [trap] `save(state, forceUpdate = false)` **silently does nothing** when the state is already initialized, `forceUpdate` is false, and `state == cachedState`. Whether a mutation is detected therefore depends entirely on the consumer's `equals` #silent-failure. If a mutable object inside the state has identity-ish equality, mutating it is invisible here and the write is dropped — pass `forceUpdate = true` on any path that mutates such an object.
- [fact] `peek { }` runs a selector against the cached instance and returns what it selects, with no clone, for checks that run every frame where `load()`'s clone is the whole cost. It has no side effects: it never initializes, and throws `IllegalStateException` before the first `load` or `save`. The cache field is `@Volatile`, so a peek or load on one thread sees any `save` another thread has finished.
- [trap] `peek`'s selector receives the live cache, and nothing enforces that it only reads. The KDoc on `peek` lists the three ways that leaks (mutating in the selector, returning a mutable part, and mutating an object after `save` stored it) #silent-failure.
- [fact] `update(forceUpdate) { }` is **fully synchronous**: it is `load().apply { update(); save(this, forceUpdate) }`, running on the calling thread and returning after the save.
- [fact] `updateAsync(forceUpdate) { }` is the same call wrapped in the injected `ServiceAsync.launchOnServiceThread`, i.e. fire-and-forget on `Service-Thread`. Because that context now comes from `AsyncFactory`, a test scheduler drains it like any other.
- [fact] `save` enqueues the consumer's `updatedEvent(clone)` onto the EventBus before writing to disk. It is the only place the framework fires that event, so **every** mutation `save` accepts announces itself, written or not, and a handler is a general "state changed" hook rather than a per-call-site one.
- [trap] That `enqueueEvent` sits **inside** the same guard as the write, so the no-op save fires no event at all: a mutation the consumer's `equals` cannot see is dropped silently *and* nothing downstream is told. A binding or handler waiting on `updatedEvent` therefore just never updates, with no failed write to notice — `forceUpdate = true` is what fixes both halves at once #silent-failure.
- [trap] The event is enqueued *before* `stateService.saveState`, and `enqueueEvent` returns immediately, so a handler can observe the new state while the disk write is still in flight or has yet to begin. Never treat receiving the update event as proof the save file is on disk #order-dependent.
- [fact] **A consumer decides what reaches the disk by overriding `SingleFileSaveStateService.saveState`**, the one function in that class that is `open`. Not calling super skips the write. `GameStateService` calls it last, so the state is already cached, and `save` has already enqueued its update event; only the file keeps what was last written. Saving an equal state later does not retry a skipped write, since the equality guard returns first; it takes `forceUpdate = true` or another change. `GameStateServiceTest` pins the end result: cached, announced, and the file unchanged. It does not pin the order.
- [fact] `SingleFileSaveStateService.saveState` writes `<filename>.tmp` beside the save and moves it over the save atomically (`replaceFile`, shared with `SettingsStore`), so a crash of the process leaves the old save or the new one whole. It writes in place instead when the save is a symbolic link, or, after logging a WARN, when the temporary file could not be opened or its move was refused; a crash then can leave part of a save. Killing a process that saved in a loop 60 times left 45 empty saves with the plain overwrite it replaced and none with this (2026-12-29, ext4 on WSL2) #measured.
- [fact] A crash can leave `<filename>.tmp` behind. Nothing reads it, `clearSavedFile()` does not delete it, and the next save overwrites it.
- [risk] A save is not forced to the disk (`FORCE_SAVES_TO_DISK` in `SingleFileSaveStateService.kt`; settings are), so losing power or the operating system soon after a save may lose that save and the one before it. Not observed. Forcing costs time on whichever thread saves, the caller's for `update`.
- [invariant] `saveState`, `loadState`, `hasSavedFile` and `clearSavedFile` are synchronized on the service. Without it, two overlapping saves can move a half-written temporary file into place, and a save still being written can put back a save that was just cleared. Loading takes the lock because Windows is expected to refuse the move while the save is open for reading, which would send the save down the in-place path; that was not measured. An override of `saveState` holds the lock only inside its super call, and two services over one file do not share it #silent-failure.
- [invariant] `writeFile` in `ReplaceFile.kt` writes through a `FileOutputStream`, not a `FileChannel`: Java refuses to write to a channel on an interrupted thread, so a save there would fail. `ReplaceFileTest` pins it.
- [trap] An override that asks whether the file is there has to choose between `hasSavedFile()` and a bare existence check. `clearSavedFile()` empties the file before deleting it, so a failed delete leaves an empty file, which `hasSavedFile()` counts as absent. `hasSavedFile()` also decodes the whole file. When it cannot, it throws `InvalidSaveFileException`, or sets the save aside when the service opted in. Neither can tell a deleted save from one never written: the first `load()` calls `saveState` because there is no file, so an override that skips on that alone never creates a save #silent-failure.
- [trap] By default nothing in the framework catches `InvalidSaveFileException`, so it leaves the first `load()`, and a save that does not decode stops every start of a consumer that does not catch it there. A service constructed with `setAsideUndecodableSave = true` treats such a save as none: `hasSavedFile()` copies it to `<filename>.unreadable-<n>`, clears it, logs one ERROR line and returns false, so `load()` starts a new state. The copy rule is `replaceUndecodableFile` in `ReplaceFile.kt`, shared with `SettingsStore`.
- [fact] With that option, a save that cannot be copied is left alone, with no part of a copy beside it, and still reported as none, so the new state `load()` saves overwrites it with no copy kept. On a disk that takes no writes that save throws out of `load()`, as on a first start. A file whose bytes cannot be read throws `GdxRuntimeException` with or without the option and is never replaced. `loadState()` ignores the option and throws on any save that does not decode.
- [trap] With that option `hasSavedFile()` is not a pure query: it can move the player's save out of the way #silent-failure.
- [fact] `load()` initializes from `stateService.loadState()` when `hasSavedFile()` finds a save, otherwise builds `initNewState()` and immediately saves it. It is the only path that reads the save file, so a first `load()` is not a pure read: in a process with no save yet it writes one.
- [trap] `save` also initializes. On an uninitialized service its guard passes on `!isInitialized`, so it fills the cache, fires the update event and writes the file without ever reading the save already on disk, which it overwrites. A `save` before any `load` therefore discards an existing save silently, and `load()` afterwards returns the saved state rather than the file's old contents #silent-failure.
- [risk] Initialization is check-then-act with no lock, so two threads making the first `load()` at once can both run `initNewState()` and `saveState()`. Not observed; it needs two threads to reach an uninitialized service.

## Relations

- see_also [[Interception]]
- see_also [[Logging]]
- see_also [[Development API Harness]]
- see_also [[Seeded Randomizer]]
