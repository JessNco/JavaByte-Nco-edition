# Testing

This document describes the test suite: what each part proves, how to run it, how to add to
it, and what it does not cover.

## The idea

An emulator can be wrong in four different ways, and each needs its own kind of test.

| It could... | So the suite... |
| --- | --- |
| compute the wrong result | runs harmless programs on the real JVM and in the emulator and compares the output |
| miss or misreport behaviour | runs programs that behave like malware, and real malware, and checks the report |
| let the sample out | attempts escapes and then inspects the real machine |
| fall over on hostile input | feeds it damaged and invalid class files and requires a clean answer |

A fifth part checks the promises made to callers: config format, commands, exit codes and the
report layout.

Where possible a test has no hand-written expected values. The real JVM is the reference for
correctness, and the property "never an internal error" is the reference for robustness. Tests
of reported behaviour do need stated expectations; those are written as data, not code (see
[Scenarios](#scenarios)).

## Running

```bash
mvn verify
```

That runs everything that needs no malware and no Python: about 300 tests in a couple of minutes.
It also writes a coverage report to `target/site/jacoco/index.html`.

| To run | Command |
| --- | --- |
| One test class | `mvn verify -Dtest=SimulatedCorpusTest` |
| A longer fuzz hunt | `mvn verify -Dtest=FuzzTest -Djavabyte.fuzz.iterations=3000 -Djavabyte.fuzz.seed=77` |
| The native bridge tests | `JAVABYTE_BRIDGE_PYTHON=/path/to/venv/bin/python mvn verify` (see [NATIVE.md](NATIVE.md)) |
| The real-malware tests | `JAVABYTE_SAMPLES=samples mvn verify -Dtest=RealCorpusTest` (see [below](#real-malware)) |
| That `scripts/run-isolated.sh` runs the jar of the version in `pom.xml` | `scripts/test-run-isolated.sh`, with stand-ins for Java; it then starts a real isolated run and checks from inside that only the output folder and the private `/tmp` can be written, that named files are visible and their neighbours are not, and that there is no network, capability or terminal (CI runs it and requires the isolation part) |

Tests that lack what they need are reported as *skipped*, never as passed.

The desktop app in `gui/` has its own Rust tests, browser accessibility checks, a Linux
accessibility-bus check and a network-containment test. They are described, with how to run
them, in [gui/README.md](../gui/README.md#testing). One Java test belongs to them:
`ContractSamplesTest` writes real tool output into `gui/crates/protocol/tests/tool-output/`,
and CI fails if the committed copy drifts from what the tool produces.

## The parts

| Test class | Tests | What it proves |
| --- | --- | --- |
| `DifferentialTest` | 16 | Language features, the JDK boundary, threads, stack-trace-keyed decryption, reflection, method handles, proxies and executors, method handle lookups among overloads of the sample's own classes and lookups that must fail (`guest/HandleOverloads`), asynchronous tasks that run beside their caller and future timeouts (`guest/AsyncTiming`), asynchronous tasks that fail, run-time annotations on the sample's classes, and `clone()` and the atomic field updaters print exactly what a real JVM prints, with no gap events; uncaught-exception handlers, interrupts of threads in every kind of wait, executors stopped with `shutdownNow` and `cancel(true)`, and monitor ownership (`guest/ThreadSignals`); classes whose static initialisers fail, and what the report says about them (`guest/FailedInitialisers`); values kept per class and reflective calls, as Kotlin reflection uses them (`guest/ClassCaches`); a provider with algorithms of its own, run behind the JDK's engine objects in both settings of `environment.providerCode` (`guest/OwnAlgorithms`); Java serialization of the sample's own classes, the bytes of every stream included (`guest/Serialized`, run on a real JVM of its own) |
| `BytecodeTest` | 8 | Bytecode the Java compiler never emits: every stack-shuffling form, JSR/RET, wide instructions, obfuscator-style `invokedynamic`, arrays cloned through `Object.clone` as Kotlin and shrinkers write it; and that unverifiable code becomes a `VerifyError`; type tests against JDK classes the analysis JDK lacks but the emulator answers for are not gaps |
| `SimulatedCorpusTest` | 82 | Malware, limit and limitation scenarios (below) |
| `LoaderTest` | 9 | Second stages are followed from `URLClassLoader` (network and file), `Lookup.defineClass` and `Unsafe.defineClass`; decoy archive entries, missing manifests, bare class files and directories |
| `BehaviourTest` | 7 | `defineClass` routes, lazy loading through the sample's loader, hooks, file fixtures |
| `ContractTest` | 19 | Config loading, overrides and every validation error; each command and exit code, `disasm`, `validate` and `schema` included; report fields; that identical runs give identical reports |
| `StreamingTest` | 9 | The `--events jsonl` stream matches the report; `--progress`; a stop sent on `--control stdin`, and the end of that input, end the run and keep the report; a stop through `RunControl`; unknown stream options are usage errors; the trace survives a killed process; a question (`network.remoteJars: ask`) is a `question` record answered with `allow N` or `deny N`, and without a stream it is printed on standard error |
| `SteeringTest` | 12 | A run that stops says where, why and what to try, and the suggestion pasted into the next run gets past that point; `run-argument`; `interventions[]`; names from the sample cannot widen a suggested pattern |
| `ContractSamplesTest` | 2 | Real tool output is written to `gui/crates/protocol/tests/tool-output/`, where the desktop app's Rust tests read it (see above) |
| `report/ArtifactsTest` | 9 | Saved artifact paths use `/` on every system and names are made safe on Windows too; saved files count against `limits.maxWrittenBytes`; a crafted native library is described quickly |
| `FuzzTest` | 5 | About 1,350 mutated inputs by default: corrupted class files, invalid instruction streams, damaged archives, and corrupted class files given to the disassembler. None may end as `internal-error`, throw, or overrun its limits |
| `ModernJdkTest` | 11 | Java 21 thread builders run their threads on the scheduler; the default socket factory and the trust manager factory reach the simulated network; key derivations, hashes and MACs are recorded with their inputs; a loop of hashes cannot push keys out of the report; `trace.previewLength`; Java 21 pattern switches and `sun.misc.Unsafe` field, array and memory access print what a real JVM prints, from fixtures under `src/test/resources/java21` and `unsafe` that the test compiles itself (the build's `--release 17` allows neither; the pattern-switch test is skipped before Java 21); Unsafe access to JDK objects and unallocated memory is refused with a gap |
| `LibraryVersionTest` | 2 | Methods and static fields that a class-path library lacks are answered with objects of the library's, reported under the class the sample called, and can be hooked; a walk along such objects ends, and none of the sample's own classes is built; the same for a missing class that returns the library's types, as Kotlin's coroutines do |
| `ServiceLookupTest` | 4 | A `ServiceLoader` lookup finds the providers of every jar on the class path, each from its own service file, the sample's first; `getResources` lists a resource once per place and each URL opens its own place's copy; two jars with one file name and a class-path directory are told apart, and a URL into a jar without the entry finds nothing; an archive that repeats one entry name 200,000 times loads at once |
| `ResourcePlacesTest` | 4 | The `ResourceShapes` fixture prints what a real JVM prints, with the simulated machine's paths: the connection of a `jar:` URL is a `JarURLConnection` that gives the entry, the manifest and the archive (also after the sample deleted its file); a sample given as a directory has `file:` URLs and a code source ending in a slash; a directory is a resource where the jar has an entry for it or the place is a directory, and not otherwise; a loader the sample made finds by itself only what its own jar holds |
| `RemoteJarTest` | 7 | `network.remoteJars` with the `RemoteStage` fixture and an archive in the config's web answers: `on` fetches each archive once, answers entries from that archive only (never the sample's own file at the same path), unpacks the same bytes from a mirror once, fails as a JVM does for a 404 and for a body that is no archive, and a class loaded from the archive runs; `ask` asks once for each address and does as answered; with nobody to ask nothing is fetched; a stop ends a wait, and waiting is not counted against the time limit; the option takes only its three values; an address no web answer covers goes to the download helper, which refuses this computer and private networks (the test's own server is never asked); `network.mode: offline` rules a download out |
| `RemoteFetchTest` | 7 | The download helper against a server on this computer, which only a test may ask: through the helper process it makes one GET named as the sample's Java, with nothing of its own; it refuses this computer and private networks otherwise; redirects are followed, recorded and checked like the first address (none to `file:`, at most 5); a 404 gives its status; only `http:` and `https:` addresses without credentials are asked. No test reaches another computer |
| `EscapeTest` | 1 | About a hundred escape attempts leave no file, process, thread or connection on the real machine |
| `TypeConfusionTest` | 6 | Generated classes whose calls and field instructions name one class with another object underneath (the Java compiler never writes these), a static JDK method reached through a simulated object, and a stream filter meant to switch the deserialization guard off. Each must leave the real JVM and disk untouched |
| `HostCallbackTest` | 8 | Runs the `HostCallbacks` fixture against a local listener. It checks URLs in collections, providers and loaders handed to JDK code, reverse lookups and the loader hierarchy for Java 8 and 17 profiles. Its provider-route test scans `java.base` for allow-listed methods returning a `Provider` and fails on any that has no stub |
| `LoaderShellTest` | 8 | A sample's own subclass of `URLClassLoader` is built on the simulated loader, so neither the guest nor JDK code can make it fetch from its URL; direct subclasses of `ClassLoader` and `SecureClassLoader` (the `OwnLoader` fixture) still define and load classes from bytes, while JDK code calling them, on a host or an emulator thread, sees no class or resource of the emulator's own class path; the application loader is a `URLClassLoader` with the sample's class path on the Java 8 profile and not one on Java 17 (the `SystemLoaderPath` fixture); the text of built-in loaders, concatenated dates and threads, and reflective stacks |
| `MachineProfileTest` | 13 | The `Recon` fixture asks what anti-analysis code asks (management beans, `ProcessHandle`, the screen, network interfaces, recon commands, the disk); each answer looks like a real Windows desktop, and answers to the same question through different APIs agree |
| `TimeTest` | 9 | The virtual clock on its own, validation of `timeZone` and `locale`, and that the host's own zone and locale never reach the report |
| `WiringTest` | 8 | Parts built separately work together: process input reporting, the connection type for each URL scheme, config checks shared with the network simulator, and values the simulated machine gives in more than one place |
| `vm/VmInternalsTest` | 8 | Component checks of hooks, traces, class naming and exception wording, without running guest code |
| `vm/GuestTextTest` | 4 | Text the guest can read never names the emulator: class names of simulated objects, stand-in identity hashes, and what a JDK thread meets when it calls a guest lambda |
| `env/NetworkSimulatorTest`, `env/SimHttpConnectionTest`, `env/SimProcessTest`, `env/VirtualFileSystemTest` | 16 | Address checks before the run; the connection class for `http:` and `https:`; standard input written to a launched process reaches the report; renaming a directory moves its contents |
| `stubs/FileUrlPathTest` | 3 | The one conversion from a `file:` URL to a virtual path |
| `nativebridge/NativeBridgeProtocolTest` | 8 | The Java side of the native bridge protocol, without Python: every callback gets exactly one answer, whatever it does |
| `cli/InspectionTest` | 3 | `inspect` reads a sample with the same code as `run`, so the two agree |
| `cli/HostLookupBackstopTest` | 2 | In a separate JVM: once the backstop is set, no host name reaches the system resolver, while `localhost` and address literals still work |
| `SafetyTest` | 15 | Simulated classes override every method of the JDK class they replace; dangerous classes are not on the allow-list |
| `NativeTest` | 5 | Native library description, plugin handlers, load failures |
| `NativeBridgeTest` | 3 | A test DLL runs in the CPU emulator and calls back into Java. Needs `JAVABYTE_BRIDGE_PYTHON` |
| `RealCorpusTest` | 10 | Nine MalwareBazaar samples behave as recorded. Needs `JAVABYTE_SAMPLES` |

### Fixtures

Test programs live in `src/test/java/dev/javabyte/guest/`.

- `guest/` holds harmless programs (`Basics`, `Advanced`, `Concurrency`, `StackKeyed`,
  `Introspection`). They run on the real JVM as well, each time in a class loader of its own so
  that static state cannot leak between tests.
- `guest/sim/` holds programs that imitate malware. **They are only ever interpreted.** They
  use made-up `.test` domains and would be harmless-to-useless if run, but no test calls their
  `main`, and none should.
- `GeneratedClasses` writes class files with ASM for bytecode that cannot be expressed in Java.

## Scenarios

A scenario is a YAML file that names a sample, gives one or more configs to run it with, and
states what the report must then contain. `ScenarioRunner` does the rest. Adding a technique to
the suite usually means writing a fixture and a scenario, with no new test code.

```yaml
description: An HTTP command-and-control session driven entirely by canned server answers.
techniques: [http-c2, http-rules, command-execution]
fixture: dev.javabyte.guest.sim.HttpRat      # or, for real malware: sha256, family, source
stages:
  - name: session
    config:                                  # any emulator config; see CONFIG.md
      network:
        http:
          - {url: '/task\?id=\w+&n=1$', body: 'exec whoami /all'}
    expect:
      outcomes: [exit]                       # each must occur; internal-error never may
      stdout: ['^uninstalled$']              # a printed line must match
      notPrinted: ['^unreachable']           # no printed line may match
      events:                                # each must match between min (default 1) and max events
        - {category: process, action: exec, where: {command: '^cmd\.exe /c whoami'}, because: why this matters}
      absent:                                # none of these may occur
        - {category: net, action: connect}
      artifacts: ['dropped/.*stage\.bin$']   # a saved file must match
      maxGaps: 0
```

Values under `where` are regular expressions matched against the event's data fields. A stage
can take its sample from a file the previous stage produced, with
`sampleFromArtifact: 'dropped/.*\.jar$'`; that is how droppers are followed through their
stages. A stage marked `nativeBridge: true` runs only when the bridge is available.

Write `because:` on any expectation whose purpose is not obvious. It is printed when the
expectation fails, and it is what tells the next reader whether the test or the emulator is
wrong.

### Simulated malware (`corpus/simulated/`)

| Scenario | Technique |
| --- | --- |
| `persistence-windows`, `persistence-linux` | Run keys, scheduled tasks, startup folder; cron, autostart entries, shell profiles |
| `anti-analysis-clean`, `-detected-user`, `-detected-tools`, `-hook-bypass` | Sandbox checks by user name, process list, MAC address, debugger and sleep timing; a config hook that defeats them. On the default machine the hardware, process list, network interfaces and built-in commands look like a desktop |
| `anti-analysis-detected-debugger` | Debugger and CPU checks on the detected path: `jvmArguments` with a debugger agent and a single processor |
| `anti-analysis-detected-hardware` | Memory and screen checks on the detected path, through the management bean and `java.awt.Toolkit` |
| `emulator-tells` | JVM-made exception messages, stack traces and the application loader's class read as a real Java 8 runtime's |
| `timing-clocks`, `timing-timed-waits` | One consistent virtual clock; delayed tasks, `parkNanos`, future timeouts, timed joins and waits take their full virtual time, and a notify still ends a wait early |
| `timing-region-default`, `timing-region-configured` | The time zone and locale are the simulated desktop's, or those set in the config, never the analysis computer's; every date source follows `clockStart` |
| `timing-threads` | Thread checks see a real Java 8 JVM: main has id 1, and the thread list holds the JVM's system threads but no debugger thread |
| `timing-parallel` | Parallel APIs beyond `parallelStream` give the right answer without any real thread |
| `http-rat`, `http-rat-offline`, `http-rat-idle` | Command loop over HTTP driven by rules; no network; no commands |
| `http-client`, `http-client-offline` | The same over `java.net.http.HttpClient`: text, byte, stream and file bodies each way (a download saved to the virtual disk), a handler of the sample's own, `sendAsync`, an error status; no network |
| `exit-shutdown-hooks` | `System.exit` runs the shutdown hooks and `deleteOnExit`, `Runtime.halt` runs neither; environment variables are found in any case on Windows |
| `nio-collector` | A sample written with `java.nio.file`: download through a channel, `walkFileTree` with a skipped folder, glob and attribute filters, encryption in place through a `FileChannel` |
| `exfiltrator` | The plaintext, generated IV and additional data of an encrypting cipher, and the arguments of blocked and placeholder calls, are in the report; a loop of such calls is reported eight times |
| `shell-recon-windows`, `-linux` | Built-in commands through `cmd /c` and `sh -c`, with redirections and chains, from the registry and PowerShell; output sent to a file stays unanswered and says so |
| `hidden-randomness` | Keys, key pairs, IVs, padding and signatures the JDK makes without being given a random source come from `randomSeed`; a default AES key has the advertised Java's 128 bits |
| `async-worker` | A `CompletableFuture` task runs beside its caller on a daemon common-pool worker; a future that gets no answer times out and the fallback runs |
| `http-redirects` | A redirect is followed to the server that holds the payload, each hop its own event; what each client follows, the POST to GET change, the 20-hop limit, no credentials to another server |
| `cipher-into-buffers` | Plaintext a cipher writes into the caller's array, a buffer or an output stream, and a wrapped session key, are in the report |
| `seeded-key` | A key drawn from a `SHA1PRNG` seeded with a password is the real JVM's key, so a config encrypted on one decrypts |
| `http-body-after-connect` | A body written after `HttpURLConnection.connect()` is in the request; a connection never asked for its response is reported as never sent |
| `remote-jar-off` | By default a `jar:http://...!/entry` link fetches nothing: the attempt is recorded once for each archive, the sample gets a refused connection and never its own file at that path |
| `constructor-entry` | A constructor as the entry point, as for a Forge mod class; the framework object it is passed is a placeholder |
| `event-handler-entry` | Event handlers as entry points with no event given: the event is built with its own constructor, or is a placeholder where it cannot be, so a handler that refuses null still runs; the report names what was made up |
| `odd-strings` | A decoded string holding half a surrogate pair; the trace and report are still written and keep the value |
| `legacy-text` | The default charset and line ending are the simulated machine's: a string obfuscator that goes through `new String(bytes)` decodes its address on Windows-1252, and a dropped batch file has CR LF; on the Linux machine UTF-8 and LF |
| `typed-config` | A sample that reads its configuration with a `TypeToken`-style class: generic superclass, field, method and interface types of its own classes are what a JVM reports |
| `nio-rat` | A command loop over `SocketChannel` (blocking, then with a `Selector`) and over `AsynchronousSocketChannel`: the endpoint, the bytes sent and the scripted answers are in the report |
| `crash-handler` | A default uncaught-exception handler that reports the crash and relaunches runs when a worker thread dies and when the main thread dies; an interrupt ends a thread that waits for ever |
| `socket-rat`, `socket-rat-tls`, `socket-rat-reconnect` | Binary protocol over a socket; TLS; reconnect loop |
| `stealer` | Credential file theft, in-memory zip, AES-GCM, HTTPS upload |
| `ransom` | Directory walk, file encryption, note, backup removal |
| `background` | Timers, scheduled executors, asynchronous futures, shutdown hooks |
| `service-loader`, `service-loader-none` | `ServiceLoader` as SLF4J 2 uses it: providers from the sample's service file, checked as a real loader checks them (missing, not a subtype, no public constructor, a JDK class skipped) and built in the interpreter; with none, the no-op fallback |
| `own-provider`, `own-cipher` | A sample's own security provider: registered for the run and answered by the JDK for algorithms the JDK has; a cipher and a digest of the sample's own making run in the emulator and decrypt its server address, and table entries naming a JDK class, a class of the tool or no class construct nothing |
| `missing-class-expected` | A library that tests for an optional class by catching `NoClassDefFoundError`, as SLF4J 1.7 looks for its binder, gets the error and falls back; code that only catches `Throwable` still gets the placeholder |
| `missing-game-enum` | A mod that loops over a missing game enum's `values()`, keeps them in a static table and switches on one gets one placeholder constant instead of `null`, and reaches its payload; a walk from that constant to its neighbours ends; reading a constant is a gap, not a policy block |
| `missing-class-literal` | A module constructor that uses a missing game class's literal (to key a map, to read its name) gets a class object with the name and no members, the same object each time, and the mod reaches its payload; code that catches `NoClassDefFoundError` around the literal gets the error |
| `missing-allocator` | A mod that copies a font into a buffer from a missing native-memory library (LWJGL's `MemoryUtil`) gets a zeroed buffer of the size it asked for and reaches its payload; a call that names no size, or an impossible one, still gets null |
| `missing-class-uses` | Uses of a missing class that are no call on it are each reported and the sample reaches its payload: a type test, a cast, a new array (one and two dimensions), fields inherited from a missing superclass (read back as written), `Enum.valueOf` on a missing enum (the constant itself), an instance from the class object and from a constructor looked up on it; code that catches `NoClassDefFoundError` around `instanceof` gets the error, and a test of `null` does not |
| `desktop` | Screen capture, clipboard, dialogs and browser launch are blocked and reported |
| `serialized-config` | Deserialization of a config; the filter stops a gadget class |
| `object-packets` | A remote-access tool sends its server a serialized object of its own class and carries out the one that comes back |
| `file-operations` | Every common file API against the virtual disk |

### Limits and limitations (`corpus/limits/`)

Each limit has a scenario that reaches it and checks the outcome and that evidence gathered
before the limit survives.

| Scenario | Limit | Outcome |
| --- | --- | --- |
| `limit-instructions` | `limits.maxInstructions` | `instruction-limit` |
| `limit-timeout` | `limits.timeoutSeconds` | `timeout` |
| `limit-call-depth` | `limits.maxCallDepth` | A `StackOverflowError` the sample can catch |
| `limit-sleeps` | `limits.maxSleeps` | `sleep-budget` |
| `limit-cleaner-thread` | `limits.maxSleeps` | A daemon cleaner thread polling `ReferenceQueue.remove(timeout)` is stopped on the sleep budget; no `timeout` |
| `limit-silent-loop` | `limits.maxSilentInstructions` | Event `lifecycle.silent-loop`; the spinning thread is stopped and the rest finishes |
| `limit-blocked` | (deadlock detection) | `blocked` |
| `limit-tasks` | `limits.maxTasks` | Event `thread.task-limit-reached` |
| `limit-written-bytes` | `limits.maxWrittenBytes` | `policy` |

`limits.maxEventsPerCategory` is checked in `ContractTest`.

Each documented limitation has a scenario that pins down what happens instead. The point is
that a limitation is always visible in the report and never a silent wrong answer. When one is
lifted, its scenario fails and names the documentation to update.

| Scenario | Limitation | What the report shows |
| --- | --- | --- |
| `limitation-websocket` | WebSocket is not simulated | `gap.unsupported`; no connection |
| `limitation-server-socket` | Listening sockets never accept | `net.listen` with the port |
| `limitation-udp` | UDP is not simulated | `policy.blocked`; the DNS lookup is still seen |
| `limitation-virtual-time` | Time is virtual | An hour of sleep passes at once on every clock |
| `limitation-native-unbound` | Native code needs the bridge | `native.call`, result zero |
| `limitation-native-missing-library` | A library must be on the virtual disk | `UnsatisfiedLinkError` |
| `limitation-jdk-annotation` | Annotations of the sample's own types are read; a JDK annotation type on a sample class is present, but its object is not built | `gap.unsupported` |
| `limitation-missing-class` | Missing libraries become phantoms, unless the code catches `NoClassDefFoundError` (`missing-class-expected`) | `gap.missing-class` |
| `limitation-nested-jar` | Jars inside the jar are not mounted | Readable as data, classes not found |
| `limitation-no-parallelism` | Threads are interleaved | Unsynchronised writers finish; the run is repeatable |

No GUI is covered by `desktop`, the deserialization filter by `serialized-config`, and
non-Windows native libraries by `NativeBridgeTest`.

## Real malware

`RealCorpusTest` runs the scenarios in `corpus/real/` against samples from
[MalwareBazaar](https://bazaar.abuse.ch/).

> **The samples are live malware. They are not in this repository and must never be added.**
> The emulator reads them as data and never starts them. Even so, fetch and test on a machine
> you can discard, and prefer `scripts/run-isolated.sh` when running the tool by hand.

```bash
pip install pyzipper
MB_AUTH_KEY=<your key> scripts/fetch-corpus.py samples
JAVABYTE_SAMPLES=samples mvn verify -Dtest=RealCorpusTest
```

`fetch-corpus.py` reads the hashes from the scenario files, so the two cannot drift apart. The
test checks each file's SHA-256 before using it. Set `JAVABYTE_SAMPLES_REQUIRED=true` to make
a missing sample a failure instead of a skip. Without samples the scenario files are still
checked for completeness and valid patterns, so they cannot rot unnoticed.

These tests are deliberately not part of CI: a public pipeline should not download malware.
Run them before a release and after any change to the interpreter, the router or the stubs.

| Scenario | Family | What is checked |
| --- | --- | --- |
| `strrat` | STRRAT | First run: decrypted config with both C2 hosts, scheduled task, startup copies, relaunch. Relaunched copy: C2 connection, WMIC fingerprinting |
| `adwind` | Adwind/jRAT | Three chained stages: dropper, RSA+AES config and four classes defined in memory, third stage |
| `ratty` | Ratty | Run key, C2, bundled keylogger DLL described; with the bridge, the two `SetWindowsHookExA` calls |
| `silentnet` | SilentNet | Relaunch argument; DNS-over-HTTPS and blockchain RPC endpoints over TLS |
| `irahook-qprotect` | IRAHook | No main class; with the mod entry point, calls hidden behind the sample's own `invokedynamic` resolve and the RPC requests appear |
| `discord-stealer` | (untagged) | About thirty profile paths probed; a planted profile is read |
| `runelite-agent` | (untagged) | Java agent entry point; DES and Blowfish strings decrypted; its `HttpClient` requests recorded with the token header |
| `funrat-skidfuscator` | FunRAT (tagged) | Two layers of string decryption. **Limitation:** stops at a missing Minecraft class |
| `bombay` | Bombay | **Limitation:** stops at the missing Fabric loader; the report names the class |

Two of the nine are kept as limitation cases on purpose. A corpus of only successes would
hide where the tool stops.

## Coverage

`mvn verify` measures which lines of the emulator the tests execute. With the real samples and
the native bridge the figures are about 79% of lines and 66% of branches; without them a few
points lower.

| Package | Lines | Notes |
| --- | --- | --- |
| `config`, `model`, `shell`, `cli`, `report` | 90% or more | |
| `vm` (interpreter, router, scheduler) | 86% | The uncovered part is mostly rarely used reflection and error paths |
| `host` | 84% | |
| `stubs` | 75% | Many small stubs for rarely used JDK methods |
| `env` | 64% | By design: each simulated class overrides every method of its JDK parent, most of which no sample calls. `SafetyTest` checks they exist |
| `nativebridge` | 56% | Error handling for a failing Python process |

Coverage shows what was executed, not what was checked. The differential tests are the strong
evidence for correctness; coverage is there to point at code no test reaches.

## Cost of the live features

`trace.log` is now written line by line as events happen, and `run --events jsonl` serialises
each event as it is recorded. Both cost a fixed amount per event, not per instruction, measured
with a benchmark harness that runs the same sample repeatedly in one JVM (interleaved modes,
median of 15 rounds after warm-up; 17 November 2026):

| Cost | Per event |
| --- | --- |
| Writing and flushing a trace line | about 4 µs |
| Serialising and writing a stream record | about 3 µs |

A typical run records tens to hundreds of events, so the two add a few milliseconds at most.
The worst case is bounded by `limits.maxEventsPerCategory`: at the default 20,000 per category,
a run that fills every category spends at most about two seconds on them, in a run that must
already have executed for far longer to produce so many events.

The phase 1 plan set the budget as "at most 2% on the differential fixtures". That was the
wrong yardstick: those fixtures finish in 4–25 ms, so even microseconds per event show as 10–30%
there, while on any run lasting a second or more the cost is well under 1%. The budget is now
stated per event (under 10 µs for both together), which is what scales with use.

## What the suite does not prove

- **Containment is tested, not proven.** The escape attempts are the ones we thought of.
- **Fuzzing is shallow.** Mutations are random, not guided by coverage, and start from two
  fixtures.
- **Real behaviour is checked against the emulator's earlier output**, reviewed by hand, not
  against a run on a real machine.
- **Linux samples** are covered by simulated scenarios only; no real Linux-specific sample is
  in the corpus.
- **Performance** has no test. A change that halves interpreter speed would pass.
- **Timing inside a millisecond** is approximate: the virtual clock charges 1 ns per
  instruction and 1 µs per read (more in a tight polling loop), so the count of clock reads and
  instructions affects the values a sample sees.

## Adding tests

| You changed or want to check | Add |
| --- | --- |
| An opcode or a language feature | Code in a `guest/` fixture. The differential test picks it up |
| Bytecode javac cannot produce | A generator in `GeneratedClasses` and a test in `BytecodeTest` |
| How a behaviour is reported | A fixture in `guest/sim/` and a scenario in `corpus/simulated/` |
| A new limit, or a limitation lifted or added | A scenario in `corpus/limits/` and a row in the tables above |
| A config key, command, exit code or report field | A case in `ContractTest` |
| The event stream, progress or stopping a run | A case in `StreamingTest` |
| A new way out of the sandbox | An attempt in the `Escape` fixture |
| JDK code acting on an object the sample built | A case in the `HostCallbacks` fixture and `HostCallbackTest` |
| A call or field access that names the wrong class for its receiver | A generated class in `TypeConfusionTest` |
| A JDK constructor reached through a sample's subclass | A nested subclass and an `attempt` in the `Escape` fixture |
| A fact about the simulated machine | A question in the `Recon` fixture and a check in `MachineProfileTest` |
| Time, the time zone or the locale | A case in the `Timing` fixture and a `timing-*` scenario |
| A new simulated class | A completeness assertion in `SafetyTest` |
| A sample that showed a bug | A scenario in `corpus/real/`, after reducing the bug to a fixture if you can |

When a fuzz run fails, the message names the seed and iteration and groups failures by cause.
Reproduce with the same `-Djavabyte.fuzz.seed` and iteration count.

## Defects this suite found

Writing the suite changed the emulator. Each of these was found by a new test and fixed with
it, and the test now guards the fix.

| Found by | Defect |
| --- | --- |
| Limit scenarios | An endless write to one open file exhausted the emulator's memory instead of reaching `maxWrittenBytes` |
| Fuzzing | A damaged archive threw a raw `ZipException`; unverifiable bytecode ended runs as `internal-error` |
| Contract tests | Config type errors did not name the key; `inspect` on a missing file returned exit code 1; dropped events were not flagged |
| Determinism test | Random numbers came from real entropy; `new Date()`, `Calendar` and `java.time` read the real clock |
| Differential fixture | Nested-class reflection queries; method handles with `byte`/`short`/`char`/`boolean` arguments; proxy `toString` and identity; exceptions inside `supplyAsync` |
| File scenario | `RandomAccessFile` data methods; deleting a non-empty directory succeeded |
| Simulated corpus | `NetworkInterface` instance calls; `Map.Entry` in the deserialization filter; previews of mostly-text binary data; unreported `isFile`/`isDirectory` probes |
