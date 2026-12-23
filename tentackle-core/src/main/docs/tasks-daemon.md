# Tasks and Daemons — Background Execution

## Overview and Motivation

Long-running applications need to do work *beside* the request that triggered it: run a job later,
repeat a job on an interval, serialize jobs that must not overlap, and run supervised background
threads that can be terminated cleanly on shutdown. `tentackle-core` exports two small, related
packages for this:

- `org.tentackle.task` — a **task dispatcher** that runs `Task`s one at a time, with optional
  scheduling, repetition and mutual exclusion.
- `org.tentackle.daemon` — a **daemon supervisor** that owns the life cycle of background threads
  and shuts them down gracefully.

The two connect naturally: the default dispatcher is itself a daemon thread that can be supervised.

## Tasks (`org.tentackle.task`)

### `Task` and `AbstractTask`

A [`Task`](../java/org/tentackle/task/Task.java) is a `Runnable` that is also a
`Comparable<Task>` (so the dispatcher can order it). Most tasks extend
[`AbstractTask`](../java/org/tentackle/task/AbstractTask.java) and implement `run()`. Two properties
control *when* and *how often* a task runs:

```java
task.setScheduledEpochalTime(when);   // absolute time (epoch millis) at which to run; 0 = as soon as possible
task.setRepeatInterval(millis);       // > 0 to re-queue the task this many ms after each run
```

`AbstractTask.setRepeatInterval` also schedules the first run one interval from now. Tasks with the
same scheduled time run in the order they were added. A task that throws does not stop the
dispatcher: the exception is logged and kept as the task's `getCause()`.

### `TaskDispatcher` and `DefaultTaskDispatcher`

A [`TaskDispatcher`](../java/org/tentackle/task/TaskDispatcher.java) executes its tasks **serially**.
[`DefaultTaskDispatcher`](../java/org/tentackle/task/DefaultTaskDispatcher.java) is a `Thread` that
implements it (and `Supervisable`, see below):

```java
TaskDispatcher dispatcher = new DefaultTaskDispatcher("background");
dispatcher.start();

dispatcher.addTask(task);                 // queue a task
boolean added = dispatcher.addTaskAndWait(task);  // queue and block until it finished, false if already queued
dispatcher.waitForTask(task);             // block until a queued task finished
dispatcher.removeTask(task);              // de-queue if still pending
```

Useful operations on the dispatcher:

- **Queue inspection** — `getQueueSize()`, `isQueueEmpty()`, `getTask(id)`, `getAllTasks()`,
  `isTaskPending(task)`, `isInstanceOfTaskPending(MyTask.class)`.
- **Locking** — another thread can `lock(key)` the dispatcher to share resources with the tasks:
  while locked, no task is executed until `unlock(key)`. The returned
  [`TaskDispatcherLock`](../java/org/tentackle/task/TaskDispatcherLock.java) holds the key. Locking
  is *counter-based* by default, so any thread presenting the right key may unlock (TRIP requests,
  for example, are served by different pool threads). With `setUsingMutexLocking(true)` (before
  `start()`), the lock is a reentrant mutex that only the locking thread may release.
- **Timing** — `setSleepInterval` caps how long the idle dispatcher sleeps before polling again;
  `setDeadInterval` declares the dispatcher dead (for a supervisor) if its loop shows no activity for
  that long; `setWaitInterval` (default: half the dead interval) times out `waitForTask` if the
  dispatcher is inactive meanwhile, removing the task; `setShutdownIdleTimeout` terminates an idle
  dispatcher.
- **Termination** — `terminate()` asks the dispatcher to stop and waits up to the dead interval
  for its thread. A thread that does not stop in time, for example because a task is stuck in a
  blocking call, is marked killed, and `cleanup()` runs in the terminating thread while the
  dispatcher thread is still running. Resources owned by the dispatcher thread, such as the session
  of a session dispatcher, are left to the dispatcher thread: it runs `cleanup()` itself as soon
  as it returns (see `isCleanupDeferred()`).
- **Diagnostics** — `toDiagnosticString()`, `isAlive()`.

### `TaskListener`

Register a [`TaskListener`](../java/org/tentackle/task/TaskListener.java) on a dispatcher or on an
individual task to observe task life-cycle events.
[`TaskException`](../java/org/tentackle/task/TaskException.java) reports dispatching errors, such
as a timed-out `waitForTask`, a dispatcher locking itself, or using a killed dispatcher.

## Daemons (`org.tentackle.daemon`)

Daemons are ordinary background threads whose life cycle is owned by a
[`DaemonSupervisor`](../java/org/tentackle/daemon/DaemonSupervisor.java). A subclass creates the
daemons in `createDaemon(index)`; the supervisor checks them every check interval, restarts terminated
ones (up to a maximum start count), kills `Supervisable` daemons that report themselves dead, and kills
the `Supervisable` daemons on termination — for example on application shutdown.

A killed daemon may keep running for a while until it notices the kill or the interrupt. Its slot is
therefore restarted only after the killed daemon has terminated and has been passed to
`cleanupDaemon(daemon)`, just like a daemon that terminated by itself. Thus, a replacement never runs
alongside its predecessor, and `createDaemon` may safely reuse the resources released by
`cleanupDaemon`, such as a session.

The supervisor interrupts a killed daemon every check interval until it terminates. A daemon that
blocks without honoring interrupts — for example, socket I/O without a timeout — keeps its slot down
until the blocking call returns. Daemons should therefore use timeouts for blocking I/O.

A `Supervisable` daemon may additionally close its socket in `kill()`: a thread blocked in
`java.net.Socket` I/O then fails with a `SocketException`. Note that `kill()` usually runs in the
supervisor thread (`setDaemonNum()` invokes it in the caller's thread), so closing must not block.
`Socket.close()` itself does not wait for the blocked thread, but closing can block nevertheless:
closing a buffered or object stream wrapped around the socket flushes first, which is a write; a
positive `SO_LINGER` makes `close()` wait for unsent data up to the linger interval; closing a
`SocketChannel` (or the socket returned by `SocketChannel.socket()`) may wait for the blocked thread
to leave; and an `SSLSocket` sends a `close_notify` alert, which waits for a thread blocked writing to
the socket. Furthermore, the blocked thread notices the close only when it returns from the kernel.
Closing is thus a complement to timeouts, not a replacement.

A daemon blocked in a [TRIP](trip.md) remote invocation is released by
[`Transport.abort()`](trip.md#aborting-a-transport), which takes care of all of this: it returns
immediately and closes the connections hard in separate threads. The daemon's `kill()` aborts the
transport it talks through; its replacement gets a new transport from the `TransportManager`.

The package is a small set of capability interfaces:

| Interface                                                        | Meaning                                                                                               |
|------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------|
| [`Terminatable`](../java/org/tentackle/daemon/Terminatable.java) | something (typically a `Thread`) that can be asked to terminate **gracefully**                        |
| [`Killable`](../java/org/tentackle/daemon/Killable.java)         | a thread that may be forcibly killed                                                                  |
| [`Supervisable`](../java/org/tentackle/daemon/Supervisable.java) | a `Killable` thread that opts into supervision, allowing the supervisor extra checks and control      |
| [`Scavenger`](../java/org/tentackle/daemon/Scavenger.java)       | a cleanup service (e.g. a cleanup thread) that may bypass certain checks to avoid spurious exceptions |

[`ScavengerThreadFactory.createCleaner(name)`](../java/org/tentackle/daemon/ScavengerThreadFactory.java)
creates a `java.lang.ref.Cleaner` whose cleaning actions run in a scavenger thread. All of the
framework's cleaners are created this way. Like the JDK's cleaner threads, these threads inherit no
`InheritableThreadLocal`s and no context class loader from the thread that creates them, and they run
with priority `Thread.MAX_PRIORITY - 2`.

Because `DefaultTaskDispatcher` implements `Supervisable` (and `TaskDispatcher` extends
`Terminatable`), a task dispatcher can be placed under a `DaemonSupervisor` and torn down cleanly
together with the rest of the application's background threads.

## Which Dispatcher Do I Want?

`org.tentackle.task` deliberately knows nothing about database sessions or the UI. Two higher
layers build on it, and picking the right entry point is mostly a question of **who provides the
session**:

|                  | [`DefaultTaskDispatcher`](../java/org/tentackle/task/DefaultTaskDispatcher.java) | [`DefaultSessionTaskDispatcher`](../../../../tentackle-session/src/main/java/org/tentackle/session/DefaultSessionTaskDispatcher.java) | [`Rdc.bg(...)`](../../../../tentackle-fx-rdc/src/main/java/org/tentackle/fx/rdc/Rdc.java) |
|------------------|----------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------|
| Module           | `tentackle-core`                                                                 | `tentackle-session`                                                                                                                   | `tentackle-fx-rdc`                                                                        |
| Database session | none                                                                             | one **exclusive** session owned by the dispatcher                                                                                     | provided behind the scenes (tracker session or session pool)                              |
| Task type        | `AbstractTask`                                                                   | `AbstractSessionTask`                                                                                                                 | any lambda — wrapped into a session task for you                                          |
| Thread           | you create and `start()` it                                                      | you create and `start()` it                                                                                                           | reuses the modification tracker (or a pool)                                               |
| Typical use      | timers, repeated jobs, serializing work without persistence                      | server-side database jobs: housekeeping, imports, schedules                                                                           | moving a persistence call off the JavaFX thread                                           |

### Plain dispatcher — work without a session

The `DefaultTaskDispatcher` described above is the right choice whenever the background work does
not touch the database at all, or manages its own resources: recurring timers, protocol
housekeeping, serialized access to some non-database resource.

### `SessionTaskDispatcher` — the dispatcher owns a session

For background work *on the database*, `tentackle-session` provides
[`SessionTaskDispatcher`](../../../../tentackle-session/src/main/java/org/tentackle/session/SessionTaskDispatcher.java),
implemented by `DefaultSessionTaskDispatcher` on top of `DefaultTaskDispatcher`. It adds exactly
one thing: a [`Session`](../../../../tentackle-session/src/main/docs/session.md) that belongs to
the dispatcher thread — **exclusively**. The session must not be pooled and must not be used by any
other thread; since all tasks run serially on that one thread, they can share it safely.

Tasks extend
[`AbstractSessionTask`](../../../../tentackle-session/src/main/java/org/tentackle/session/AbstractSessionTask.java):
`addTask(...)` injects the dispatcher's session, and the task's `run()` works through
`getSession()`. Two knobs matter in long-running setups: `setSessionKeptAlive(true)` pings the
session while the dispatcher is idle, so a remote server does not consider it dead, and
`setSessionClosedOnTermination(true)` closes the session when the dispatcher terminates.

A complete example — an hourly cleanup job on its own session:

```java
public class CleanupTask extends AbstractSessionTask {

  @Override
  public void run() {
    DomainContext context = Pdo.createDomainContext(getSession());
    for (Invoice invoice : Pdo.create(Invoice.class, context).selectExpired()) {
      invoice.delete();
    }
  }
}

SessionInfo info = SessionInfoFactory.getInstance().create("jobrunner", password, "myapp");
DefaultSessionTaskDispatcher dispatcher = new DefaultSessionTaskDispatcher(
        "jobs", SessionFactory.getInstance().create(info), false, 30000, 0);
dispatcher.setSessionKeptAlive(true);
dispatcher.setSessionClosedOnTermination(true);
dispatcher.start();

CleanupTask task = new CleanupTask();
task.setRepeatInterval(3_600_000);    // re-queue one hour after each run
dispatcher.addTask(task);
```

The best-known `SessionTaskDispatcher` is one you never create yourself: the
[`ModificationTracker`](../../../../tentackle-session/src/main/docs/modification-tracking.md).
Every client (and every caching server) already runs one — a live thread with an open session that
accepts tasks like any other dispatcher. That is precisely what the desktop client exploits:

### `Rdc.bg(...)` — the JavaFX client facade

In a rich desktop client, the question is rarely "which dispatcher" but "how do I get this
database call off the FX thread". The answer is
[`Rdc.bg(...)`](../../../../tentackle-fx-rdc/src/main/docs/background-execution.md): it wraps a
lambda into an `AbstractSessionTask`, queues it on the modification tracker (or, opt-in, on a
session-pool-backed thread pool), and posts the result back to the FX thread. You never create a
thread, a dispatcher, or a session. The details — execution models, serialization consequences,
error handling — are in [Background Execution](../../../../tentackle-fx-rdc/src/main/docs/background-execution.md).

**Rule of thumb:** no database → plain `DefaultTaskDispatcher`; database jobs in a server or
standalone process → `DefaultSessionTaskDispatcher` with `AbstractSessionTask`s; JavaFX client →
`Rdc.bg(...)` and stop thinking about dispatchers.

## See also

- [Tentackle Core](core.md) — the runtime foundation that hosts both packages.
- [Tentackle Session](../../../../tentackle-session/src/main/docs/session.md) — background work that
  touches the database runs within a session context.
- [Modification Tracking](../../../../tentackle-session/src/main/docs/modification-tracking.md) — the
  ever-present `SessionTaskDispatcher` in clients and caching servers.
- [Background Execution](../../../../tentackle-fx-rdc/src/main/docs/background-execution.md) —
  `Rdc.bg(...)`, the desktop client's front end to all of this.
