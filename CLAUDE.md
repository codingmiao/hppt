# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What hppt is

`hppt` ("http", reversed) is a Java 21 tool that tunnels arbitrary TCP ports between two machines over **any** transport channel — HTTP short-polling, WebSocket, raw TCP, Kafka, or a shared directory. As long as two machines share some channel, hppt makes their ports reachable. JDK 21 is required (virtual threads are used throughout).

## Build & run

```shell
mvn clean package -DskipTests        # produces run/target/hppt.jar (shaded fat jar, main class = org.wowtools.hppt.run.Run)
java -jar hppt.jar ss ss.yml          # run the server-side service
java -jar hppt.jar sc sc.yml          # run the client-side service
```

The first CLI arg (`ss` / `sc`) selects the role; the second is the YAML config path (defaults to `ss.yml` / `sc.yml`). On startup `Run` looks for a `logback.xml` next to the jar and falls back to the bundled one. `Run.main` also sets the `logFileName` system property by joining all CLI args (`ss-ss.yml`, `sc-sc.yml`, …), which is why log filenames look odd.

Use `mvn clean install`, not `package`, when you need the demo modules to build: `kafkademo`, `usbdemo`, and `_localtest` all resolve `org.wowtools.hppt:run:1.0-SNAPSHOT` from the local repo.

Modules (parent `pom` is `packaging: pom`):
- **`run`** — the shaded fat jar; all core logic lives here.
- **`addons-kafka`** — reference **plugin** (an alternative transport packaged as a jar dropped into `./addons/`).
- **`kafkademo`** / **`usbdemo`** — reference **embedded** examples (depend on `run` and subclass the session services directly).
- **`_localtest`** — scratch module for manual end-to-end runs (pairs of ss/sc yml + a `SlowServer`); not part of the shipped jar.

Java packages are `org.wowtools.hppt.run.{ss,sc}` and `org.wowtools.hppt.common.*` — note the extra `run` segment for the entry-point packages, so paths like `run/src/main/java/org/wowtools/hppt/run/ss/...` are easy to mis-guess.

## Roles and the naming inversion (read this first)

The words "client" and "server" in this codebase refer to the **transport role**, not to whoever has the target port. This is the single most confusing thing about the code:

- **`ss`** (server-side service, `RunSs`) — runs near the **target**. It accepts transport connections from `sc`, authenticates them, and opens real TCP connections to the configured `remoteHost:remotePort` (e.g. SSH, MySQL).
- **`sc`** (client-side service, `RunSc`) — runs near the **user**. It listens on a local port (`forwards[].localPort`); when the user's app connects, `sc` carries the traffic over the transport to `ss`.

The `r` prefix (`rhppt`, `rpost`) **reverses the connection direction** — the side that normally listens instead dials out, and vice versa. Useful when only one side can initiate connections (e.g. NAT traversal via a public VPS). The forwarding semantics are identical; only who calls `connect()` vs `accept()` flips. See `_doc/config.md` for which side binds vs dials per type.

## Architecture: transport layer vs. forwarding layer

The design is a clean split: transports never touch forwarding logic. **Adding a transport does not require touching forwarding logic.** There are really three layers, not two — the middle one is the part that's easiest to miss:

**Receiver layer** (`{ss,sc}/common/Receiver` + `PortReceiver`) — the seam every transport actually talks to. Both abstract bases construct one in their constructor (`new PortReceiver<>(config, this)`), so a transport subclass never wires anything up itself:
- `Receiver` is a `sealed interface ... permits PortReceiver`. You cannot substitute a different receiver implementation without editing the sealed clause.
- On the sc side, `receiveServerBytes(bytes)` only *enqueues* into an `ArrayBlockingQueue(config.receiveQueueSize)` (default 2048, `ScConfig` only — there is no ss-side equivalent) that a dedicated virtual thread drains. That queue is the backpressure point; `PortReceiver` then does the protobuf framing, login, and session routing before handing bytes to the session manager.
- `PortReceiver` also owns transport-drop recovery (`transportDisconnected` bumps a generation counter and resets cipher/login state) and the `notUsed()` idle signal.

**Forwarding layer** (`common/`, shared by every transport):
- `ServerTalker` / `ClientTalker` — assemble/disassemble the protobuf payload, dispatch commands, route per-session bytes.
- `ServerSessionManager` / `ClientSessionManager` — track each forwarded TCP connection as a `ServerSession` / `ClientSession` keyed by an integer `sessionId`.
- `LoginClientService` — authenticates `sc` users against `ss.clients`; holds per-client AES cipher state.

**Transport layer** — each protocol implements two abstract bases:
- `run/ss/common/ServerSessionService<CTX>` (ss side) and `run/sc/common/ClientSessionService` (sc side). `<CTX>` is the transport-specific connection context (Netty channel, Kafka ctx, socket, etc.).
- A transport only has to: `init`, `sendBytesToClient`/`sendBytesToServer`, `closeCtx`, `onExit`, and call `receiveClientBytes(ctx, bytes)` / `receiveServerBytes(bytes)` when bytes arrive. The base + forwarding layer do the rest.
- Built-in transports: `post`, `websocket`, `hppt`, `rhppt`, `rpost`, `file`. `RunSs.buildSessionService` / `ClientSessionServiceBuilder.build` switch on `type`.

**Plugin transports:** if `type` is not a built-in keyword, it is treated as a fully-qualified class name and loaded by `AddonsLoader`, which builds an isolated `URLClassLoader` over every `*.jar` in `addonsPath` (default `./addons`). The class must have a single-arg constructor taking `SsConfig` / `ScConfig`. `addons-kafka` is the reference; `kafkademo` is the same thing as an embedded dependency instead of a plugin.

### Wire protocol

Payload between sc and ss is the protobuf `MessagePb` (`_doc/ProtoMessage.proto`, generated class `org.wowtools.hppt.common.protobuf.ProtoMessage`): a list of `BytesPb{bytes, sessionId, serialNumber}` plus a list of command strings. AES-encrypted end-to-end when `enableEncrypt: true` (default). Commands are single ASCII-char prefixed (see `Constant.SsCommands` / `Constant.ScCommands`): `CreateSession`, `CloseSession`, `ActiveSession`, `Heartbeat`. `sessionId` is allocated by sc and tells ss which target TCP connection the bytes belong to. `TalkMessage` (de)serializes to/from this protobuf.

### Lifecycle, restart, reconnect

Two distinct recovery mechanisms — don't conflate them (config docs call this out explicitly):
- **`restartDelayMillis`** — the outer `RunSs` / `RunSc` loop. When a service fully `exit()`s, the loop waits this long and rebuilds a fresh service. `ss` also does bounded startup retry (3 attempts, 10 s apart) before giving up.
- **`transportReconnect*`** — a live service healing its own transport drop, via `ReconnectBackoff` (exponential, `base→max` with jitter). The forwarding layer and its sessions stay alive across this; only the byte pipe is rebuilt.

`ServerSessionService.syncStart` blocks until `exit()`; `ClientSessionService.sync()` blocks on a `Condition` signaled from `exit()`. That's how the outer loop knows to restart. `ss` optionally exposes a RESTful management endpoint under the `/api/v1` prefix (health / status / sessions / clients / restart / stop) — see `_doc/management-api.md`; it stays up across service restarts. It is off unless `management.port > 0`, and a non-loopback `management.host` requires a non-empty `management.token`.

### v4 note: no Netty

The v4 refactor (commit `122d32e`) removed Netty in favor of JDK virtual threads + the built-in `com.sun.net.httpserver.HttpServer`. Two things that still look like Netty but aren't:
- **`run/.../ss/post/NettyHttpServer.java` is misnamed** — it uses `com.sun.net.httpserver.HttpServer`, not Netty. Don't "fix" imports toward Netty here.
- The `bossGroupNum` / `workerGroupNum` fields in `ScConfig` / `SsConfig` (and the matching `_doc/config.md` entries) are **vestigial/reserved** — they are no longer wired to anything.
- A patched copy of the `Java-WebSocket` library is vendored under `run/src/main/java/org/java_websocket/` for the `websocket` transport; edits there are local patches, not upstream library code.

## Configuration

`_doc/config.md` is the authoritative reference. It is maintained **by hand** from `ScConfig` / `SsConfig` / `CommonConfig` — there is no generator script in the repo, so when you change a config field, update the doc manually. `ScConfig` and `SsConfig` carry `@JsonIgnoreProperties(ignoreUnknown = true)` (`CommonConfig` does not — it only holds `enableEncrypt`), so unknown YAML keys are silently ignored. Two same-name fields must match on both ends: `type` and `enableEncrypt`.

`resources/ss.yml` and `resources/sc.yml` are **not** in the shipped jar — the shade filter excludes `*.yml` from the fat jar, so they are source-tree templates you copy out and edit. Only `logback.xml` and `debug.ini` actually get bundled. `_localtest/` has ready-made pairs (`ss.yml` + `sc.yml`, plus `test-ss-*.yml` / `test-sc-*.yml` per protocol) for manual runs against `SlowServer`.

### debug.ini

`debug.ini` is bundled in the jar and read once by `DebugConfig`'s static initializer. **Both ends must be configured identically** or the wire protocol desyncs. The keys that are actually wired:
- `OpenSerialNumber = 1` — stamps every message with a serial number, for debugging out-of-order / late-arriving messages. Off by default; `TalkMessage` / both `Talker`s branch on it.
- `OpenBufferPoolDetector` / `BufferPoolWaterline` — log when a producer/consumer `BufferPool` exceeds the high-water mark. Useful for finding the `PortReceiver` queue backing up.

`NettyResourceLeakDetectorLevel` is still in the file but nothing parses it — another Netty leftover alongside `bossGroupNum`.

## Tests

There is no automated test suite: **no JUnit dependency exists in any pom**. The `*Test.java` files under `run/src/test/java/**` are not stubs — they are ad-hoc scratch harnesses with `main()` methods (e.g. `ClientSessionManagerTest` builds a manager and binds two ports), runnable from an IDE but never by `mvn test`. Do not assume `mvn test` validates anything. Verification is manual, via `_localtest` (start `ss` and `sc` with matching yml, point them at `SlowServer`, exercise the forwarded port). `_doc/todo.txt` tracks known issues.
