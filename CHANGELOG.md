# Changelog

Notable changes, newest first. The report's JSON layout has its own version,
`schemaVersion`, which changes only when a reader could break.

## Unreleased

### Security
- Workflows are held to building, testing and packaging this project, which is what GitHub's
  terms allow Actions for: a check in CI refuses a workflow that runs on a schedule, refers to
  malware samples or a sample source, or names a host other than this platform and one listed
  download. The one request a workflow made to an unrelated site (a reachability check in the
  Windows sandbox test) now goes to this platform. `CONTRIBUTING.md` has the rules in words.
- The trust manager factory added for OkHttp handed the sample a security provider of the
  tool's own making, which the sample could write to. A provider is a table of class names the
  JDK constructs on request, so an entry followed by `MessageDigest.getInstance(name, provider)`
  made the JDK construct any class on the tool's class path (a `FileHandler` wrote a log file
  to the home directory). The factory now answers with the sample's private copy of the JDK's
  TLS provider, and `getInstance` refuses any provider object that is neither such a copy nor
  one of the JVM's own (`policy.blocked`, `kind: provider-object`). Found in review, before
  the change was merged.
- The simulated socket factories and two stubs asked an address the sample supplied for its
  host name inside the tool, which is a reverse lookup on the analysis machine's name server
  when the address has no name. They now read the name without a lookup, as the sample's own
  `getHostName` calls already did.
- Second audit pass. In the desktop app, the removal of settings that reach this computer
  (`policy.allow`, `classpath`, host files, the bridge's Python) from imported files, presets
  and report folders could be bypassed: the app and the tool read YAML by different rules (a
  repeated key, a tagged key, the line breaks only YAML 1.1 knows), so a file could show the
  app nothing to remove and still give the tool `policy.allow`. The settings are now taken
  apart as a value, and every run is started from the value the app checked, written out
  afresh, never from the text as imported or typed.
- An isolated run on Linux has a session of its own and so no controlling terminal. With one
  it could push a command into the terminal's input (`TIOCSTI`), which the shell would run
  after the run, outside the isolation.
- More routes to the real JDK closed: `StructuredTaskScope` (a real thread per fork),
  `KeyStore.Builder` and `KEM` for machine key stores, `InetAddress.getHostName` on a
  nameless address (no lookup any more, with or without the command line's backstop), and
  stubs that pass a call through now refuse file, path and class-loader overloads as the
  router does.
- What a sample can make the tool write or compute is bounded: files saved during a run
  (defined classes, payloads, libraries) count against `limits.maxWrittenBytes` (event
  `gap.artifacts-not-saved` past it), an archive is unpacked up to 1 GiB, and the native
  library parser no longer follows a crafted section table for billions of steps.
- The tool no longer reads `@file` arguments, so a sample named `@x` is a sample. The desktop
  app always names the sample by its full path.
- CI now requires the isolation tests (they used to skip themselves where namespaces were
  refused), and the check that every GitHub Action is pinned to a commit catches more
  spellings and also runs before a release.
- **A sample could run real JDK methods by naming the wrong class at a call.** There is no
  bytecode verifier, and a call was approved for the class the call site named and then
  looked up by name on the object actually there. A call naming `String` (every member
  allowed) on a `Class`, `Method` or `Runtime` object ran the real `getMethod`, `invoke` or
  `exec`, with nothing in the report. A JDK call is now made only if the method resolves on
  the named class and the receiver is an instance of it, and stubs and deny rules are also
  looked up from the receiver's real class.
- **A sample's subclass could call any constructor of an allowed JDK class.** `super(...)`
  ran the JDK constructor directly, without the per-overload policy or the file-argument
  check, so a class extending `PrintStream` with `super(fileName)` wrote a real file. The
  superclass constructor is now judged as a direct `new` is; one that is not allowed is not
  run and is reported (`policy.blocked`, then `gap.phantom-superclass`).
- A stream filter set with `ObjectInputStream.setObjectInputFilter` can no longer switch the
  deserialization guard off for that stream (reported as `policy.blocked` with
  `kind: deserialization-filter`).
- Static, protected and private JDK methods can no longer be reached through a simulated
  object that extends the JDK class (`File.createTempFile` through a simulated `File`), and
  the fields of the emulator's own objects cannot be read or written by the sample.
- Key stores and security providers backed by the analysis machine (`Windows-MY`,
  `KeychainStore`, `PKCS11`, `SunMSCAPI` and others) are refused and reported
  (`kind: machine-key-store`). `Integer.getInteger`, `Long.getLong` and `Boolean.getBoolean`
  read the guest's properties, not the real JVM's. `CodeSource.implies` and
  `ZoneRulesProvider.registerProvider` are denied.
- `init` quotes the sample path and entry class. Unquoted, a line break in a class name or a
  folder name added config keys of the sample's choosing, `policy.allow` among them.
- Text printed for people (the run summary, `inspect`, `disasm`, `trace.log`, progress) shows
  control, line-breaking and bidirectional characters from the sample as `\uXXXX` escapes, so
  a sample cannot forge report lines or send escape sequences to the terminal. JSON output is
  unchanged.
- Saved files: a name that is a Windows device (`CON`, `COM1`) gets a leading underscore, and
  a file the Windows shell reads by itself when a folder is opened (`desktop.ini`, `.lnk`,
  `.url`, `.scf` and similar) is saved with `.saved` appended. A name that clashes with an
  earlier one no longer stops the remaining files from being saved.
- Archives opened with `ZipFile`/`JarFile`: the temporary copy is deleted as soon as it is
  open (when the tool exits, on Windows), and `getName()` no longer shows its real path.
- `scripts/fetch-sample.py` writes a file only if its SHA-256 is the one asked for.
- Desktop app: settings from an imported file, a preset or a report folder lose
  `policy.allow`, `classpath` and the keys that name a file on this computer to read
  (`hostFile`, `bodyFile`, a socket rule's `file`), as they already lost the bridge's Python.
  Set them by hand if you want them. Links in an opened report folder are not followed.
- Releases are always signed. The release workflow fails if the signing key is missing, expired
  or not the one whose public half is `docs/javabyte-signing-key.asc`; the public key is no
  longer uploaded with the release it signs, and its fingerprint is in `docs/INSTALL.md`.
- What is fetched while the installers are built is fixed to a version and a checksum (the
  exceptions are listed in `docs/gui/RELEASING.md`): GitHub Actions by commit, the Tauri CLI by `package-lock.json`, the native bridge's Python
  packages (which ship in the "with native bridge" installers) and uv by hashed requirements
  files, and WiX by its package's checksum. `scripts/setup-native-bridge.sh` installs the same
  pinned packages.
- An isolated run on Linux (the desktop app's default, and `scripts/run-isolated.sh`) now has a
  read-only file system. It can write only to its output folder and to a private temporary
  folder that replaces the shared `/tmp` for the run. Before, isolation removed the network and
  hid a fixed list of service sockets, and left every file as writable as it is for the user,
  so an escape from the emulator could still have written `~/.bashrc`.
- `/run`, `/tmp` and `/dev/shm` are empty in an isolated run, instead of a fixed list of known
  service folders being hidden: sockets of agents and services nobody listed are gone too. The
  sample, the config, the tool, the Java runtime, the bridge's Python and the output folder
  stay visible at their own paths, also under `/tmp`.
- The isolated Java process has no capabilities in its namespace, so it cannot undo the mounts.
  `scripts/run-isolated.sh` used to leave it with all of them.
- If the isolation cannot be set up completely, the run does not start.
- The desktop app starts the tool, and the Windows sandbox add-on starts the program in the
  AppContainer, with a short list of environment variables. `scripts/run-isolated.sh` does the
  same. Tokens and keys in the analyst's environment are no longer passed on, and neither are
  `JAVA_TOOL_OPTIONS`, `JDK_JAVA_OPTIONS`, `_JAVA_OPTIONS` or `CLASSPATH`, which would change
  the analysis JVM itself.
- `scripts/run-isolated.sh` now needs `setpriv` (util-linux) as well as `unshare`, and treats
  `-o`/`--out` as the folder the run may write to (`./javabyte-out` for `run` without it). An
  output folder set only in the config is not writable in an isolated run: pass it with `-o`.
- JDK code can no longer reach the network on the sample's behalf. URLs in collections
  (`HashMap`, `HashSet`, `List.contains`) and `URL.sameFile` no longer cause real DNS lookups.
  `InetAddress.getCanonicalHostName` is simulated (event `net.dns-reverse`).
- As a backstop, the command-line tool turns off host name lookups for its whole JVM before it
  starts, so a lookup that a stub ever missed fails instead of sending a DNS query. `localhost`
  and address literals still work.
- The sample can no longer change the JVM's security providers: it gets private copies, and
  changes are reported as `crypto.provider-change`.
- `URLClassLoader` is simulated, including a sample's own subclasses of it, and allow-listed
  JDK methods that take a `ClassLoader`, such as `ResourceBundle.Control.newBundle`, are
  blocked. New events `class.url-loader` and `class.url-loader-add`; JDK code that tries to
  open a URL is reported as `policy.blocked` with `kind: url-open-by-jdk`.
- A sample's own direct subclass of `ClassLoader` or `SecureClassLoader` is now built on a
  simulated base too, as is `new SecureClassLoader()`. Its real parent used to be the
  emulator's own application loader, so JDK code given the loader could reach the emulator's
  class path and real resources. Now it sees only JDK classes, the sample's own `findClass`
  and the sample's resources, and `getParent()` still reports the parent the sample passed.
- What the sample writes to a launched process's standard input is now reported as
  `process.stdin` events and saved under `processes/`; it used to be thrown away.

### Anti-analysis fidelity
- The simulated machine is now one coherent desktop (Dell OptiPlex 7050, Core i5-7500, 16 GB,
  1920x1080, Windows 10 Pro 22H2). Management beans, `ProcessHandle`, `Runtime.version`, the
  screen, a loopback interface and recon commands (whoami, tasklist, wmic, systeminfo,
  ipconfig, getmac and more) answer from it. The disk looks used: system binaries, installed
  software, Desktop and Recent files. The full set of standard Java 8 system properties and
  Windows environment variables is present.
- New `environment` options: `manufacturer`, `model`, `processors`, `memoryMegabytes`,
  `screenWidth`, `screenHeight`, `processId`, `jvmArguments` and `builtInCommands`. Launches
  answered by a built-in command have `matchedRule: built-in:<program>`.
- The default local address is now 192.168.1.23 (it was VirtualBox's host-only address) and
  the default MAC address D4:BE:D9:5E:3A:9C, a Dell prefix.
- The guest has its own time zone and locale, `environment.timeZone` (default
  `America/New_York`) and `environment.locale` (default `en-US`). The analysis computer's own
  settings are never shown.
- Time is consistent: executed instructions cost virtual time, so `currentTimeMillis` and
  `nanoTime` agree, and `nanoTime` starts at a believable machine uptime. Delayed tasks,
  `parkNanos`, `Future.get(timeout)`, timed joins and timed waits all pass in virtual time.
  `Year.now`, chronologies and calendars follow `environment.clockStart`.
- Threads look like a real JVM's: the main thread has id 1 and is not a daemon, and
  `Thread.getAllStackTraces` lists the JVM's system threads. Parallel APIs no longer start
  real threads.
- JVM-made exceptions match the advertised Java 8: an implicit `NullPointerException` has no
  message, and a failed cast reads "X cannot be cast to Y". Cast and class-name messages,
  `getClass()` and loader text never name the emulator's own classes, and the application
  class loader prints as Java 8's and has a platform or extension parent.
- On the Java 8 profile the application and extension loaders are `URLClassLoader`s, as on a
  real Java 8: `getClass()` gives `sun.misc.Launcher$AppClassLoader` (or `$ExtClassLoader`)
  with `java.net.URLClassLoader` as superclass, `getURLs()` lists the sample's class path, and
  `addURL` called by reflection is reported as `class.url-loader-add` and only remembered. On
  Java 9 and later profiles the cast to `URLClassLoader` fails with the JDK's own message, and
  `Method.invoke` refuses a receiver that is not an instance of the method's class.
- `loadClass` on a sample's loader now asks the JDK before the sample's own `findClass`, as
  parent-first delegation does.
- Exceptions thrown inside JDK methods, and methods called through reflection, keep their JDK
  frames in the stack trace.
- `Package` metadata comes from the sample's `MANIFEST.MF`.

### Fixes
- A call on a missing class whose result is a class on the class path gives an object of that
  class instead of null, as a method missing from such a class already did. Kotlin mods set up
  their work with `Dispatchers.Default + SupervisorJob() + ...`; with the coroutines library
  missing and Kotlin's standard library present, that stopped them with a
  `NullPointerException`. The one instance of a Kotlin `object` is used where there is one.
- A sample's own objects go through `ObjectOutputStream` and `ObjectInputStream` (GAPS 51).
  Before, the first `writeObject` of a sample class threw `NotSerializableException`, so a
  remote-access tool that exchanges packet objects with its server, or saves its config
  object, stopped there, and the bytes that did leave named the tool's classes. Now the
  stream holds what a real JVM writes, byte for byte: the sample's class names, its
  `serialVersionUID` (declared or computed), its fields with their declared types, the
  superclass chain. `writeObject`/`readObject`, `writeReplace`/`readResolve`,
  `readObjectNoData` and `Externalizable` run the sample's methods; reading runs no
  constructor of a serializable class, only the no-argument one of the nearest superclass
  that is not, and refuses what a JVM refuses (another `serialVersionUID`, a class that is
  not serializable, no usable constructor, an object of the wrong type for its field). A
  sample's subclasses of the two streams work the same way. The streams are still the JDK's
  own and the deserialization guard still judges every class: the sample's own classes pass
  (they are interpreted), a JDK class has to be on the guard's list as before, and the JDK
  constructor a read runs for a sample class must be one policy lets the sample call. The
  list gained `Arrays.asList` lists and the plain exception classes. A stream that names a
  class of the tool itself gets `ClassNotFoundException`, as on a machine without the tool.
  Generated classes are now named `dev.javabyte.shell.gen.s<N>.<the class's simple name>`.
  Not covered: `serialPersistentFields`, a sample class built on a JDK class the guard does
  not list, serializable lambdas (GAPS 51 as narrowed).
- Single hosts can be made to fail, so a sample's backup servers, generated host names and
  "does a nonsense name resolve" check can be exercised (gap 25). `network.dns` takes `none`
  for a name that does not exist and `*.domain` keys; `network.unknownHosts: fail` makes
  every unlisted name unknown; `fail: refused` or `fail: timeout` on a `network.http` or
  `network.sockets` rule makes that server unreachable, a timeout passing in pretend time.
  `new InetSocketAddress(host, port)` for a name that does not resolve is an unresolved
  address, as on a JVM, instead of an exception.
- A network call that is refused shows where it was to go (gap 42): addresses, socket
  addresses and byte buffers in `arguments` are shown by content, and a `DatagramPacket` is
  now ordinary data, so `DatagramSocket.send` is reported with destination and payload.
- A sample's own security provider (a bundled BouncyCastle) can be registered and asked for
  algorithms (first part of gap 53). The provider is an inert table that the JDK can
  construct nothing from and is never registered with the analysis JVM; what the sample asks
  it for is answered by the JDK's implementation of the same algorithm and reported as
  `gap.provider-substituted`, or as `gap.provider-algorithm-missing` where the JDK has none.
- The code of a sample's own security provider now runs where it is needed (the rest of gap
  53): an algorithm the JDK lacks (RIPEMD160, Whirlpool, Twofish, Serpent, a `BKS` key
  store, a cipher of the sample's own invention) is computed by the provider's
  implementation, run in the interpreter behind the JDK's own `Cipher`, `MessageDigest`,
  `Mac`, `Signature`, `KeyFactory`, `SecretKeyFactory`, `KeyGenerator`, `KeyPairGenerator`,
  `KeyAgreement`, `AlgorithmParameters`, `KeyStore` or `CertificateFactory`, so keys, input
  and output appear in the usual `crypto` events, with `crypto.provider-algorithm` naming
  the class. It is found by name, alias, transformation and provider object, and with no
  provider named once the provider is registered. Signatures, key factories, key pair
  generators and key agreements always use the provider's code, since the JDK's refuses the
  provider's key objects (`ECDSA` keys). For other algorithms the JDK has too, the JDK's
  still answers by default; the new `environment.providerCode: own` runs the provider's
  there as well. The JDK is handed a provider made for the one request, whose services
  return an object the interpreter built from a class of the sample: a table entry that
  names a JDK class, a class of the tool or a missing class constructs nothing
  (`gap.provider-algorithm-missing`). Checked against BouncyCastle 1.60, 1.70 and 1.78.1.
- A method that a class on the class path does not have (another version of the library, or a
  stand-in with only some of its methods) is answered with an object of the library's when it
  returns one, instead of null, which stopped the sample at the next call. The gap names the
  class the sample called, not `java/lang/Object`; a static method is such a gap too, no longer
  `policy.blocked`; and a missing static field of a primitive type reads as zero.
- A file exists while it is still open (docs/GAPS.md 16). A file opened for writing through
  `FileOutputStream`, `FileWriter`, `RandomAccessFile`, `Files.newOutputStream` or a file
  channel is on the virtual disk from the open and shows what has been written so far, flushed
  or not, so a dropper that starts or reads back a file it never closed no longer stops at
  "file not found". It is still reported as one `file.write`, with the final content. A
  `RandomAccessFile` the sample never closed is now reported too, and an open file follows a
  rename.
- `ProcessBuilder` set-up is kept and reported (docs/GAPS.md 17). `environment()` returns one map per
  builder, and `process.exec` lists the variables added, changed (`environment`) or removed
  (`environmentRemoved`), and the `envp` given to `Runtime.exec`. `redirectOutput` and
  `redirectError` write or append the program's output to the virtual file (`file.write`) and
  leave the process's stream empty; `redirectErrorStream` merges; `inheritIO` sends the output
  to the sample's console; a `redirectInput` file's content is reported as `process.stdin`, and
  a missing one fails the start. `Process.info()` answers instead of throwing.
- `java.nio.file.Files` follows a real disk in more places (most of docs/GAPS.md 18). `CREATE_NEW` and
  `createDirectory` fail on something already there, which is how samples tell a first run from
  a later one; writing without `CREATE` to a missing file fails; writing without
  `TRUNCATE_EXISTING` overwrites in place; deleting a folder with contents throws
  `DirectoryNotEmptyException`; folders can be moved (with their contents) and copied (empty).
  Hiding, write-protecting, back-dating or re-owning a file (`Files.setAttribute` and its
  relatives, the attribute views, `File.setReadOnly`, `File.setLastModified`) is kept on the
  file and reported as the new `file.attribute` event; `isHidden`, `canWrite`, `lastModified`
  and `readAttributes` then agree, and a write-protected file cannot be opened for writing. On
  the Windows profile a leading dot no longer makes a file hidden, as on Windows.
- Randomness the JDK draws for itself is seeded from `environment.randomSeed`: a
  `KeyGenerator`, `KeyPairGenerator`, `Cipher`, `Signature` or `KeyAgreement` the sample
  gives no `SecureRandom` got the analysis machine's entropy, so session keys, key pairs,
  generated IVs, RSA padding and signatures differed between two runs of the same config.
  `Collections.shuffle(list)`, `new SplittableRandom()` and the default `RandomGenerator`s are
  seeded too, and a default AES key has the 128 bits of the advertised Java 8, not the
  analysis JVM's 256 (docs/GAPS.md 7 and most of 35; the order of `Set.of` and `Map.of` is
  still the analysis JVM's).
- `MethodHandles.Lookup.findStatic`, `findVirtual` and `findConstructor` pick the overload
  whose types are the ones asked for, also where overloads differ only in the sample's own
  classes (an obfuscator's many methods called `a`), and throw `NoSuchMethodException` for a
  method that is not there, so a sample's fallback runs. A `MethodType` that names a class of
  the sample's keeps it: `parameterType`, `toMethodDescriptorString`, `equals` and
  `toString` answer as on a real JVM (GAPS 13).
- `CompletableFuture.supplyAsync`, `runAsync` and `completeAsync` run their task beside the
  caller, on a daemon worker thread named as the common pool's or on the executor given,
  instead of inside the call. A task that waits for what its caller does next no longer ends
  the run as `blocked`. `orTimeout` and `completeOnTimeout` fire when their virtual time is
  up, `delayedExecutor` delays, and `anyOf` gives the first result (GAPS 48).
- HTTP redirects are followed. `HttpURLConnection` follows 300 to 307 as the JDK's does (same
  protocol, at most 20 hops, POST becomes GET except on 307, `getURL()` moves), unless
  `setInstanceFollowRedirects(false)` or a `setFollowRedirects(false)` in the same run;
  `HttpClient` follows 301, 302, 303, 307 and 308 under `Redirect.ALWAYS` and `NORMAL`.
  Each hop is a `net.http` event and can have a rule, so the address a shortener leads to is
  in the report; `Authorization` is not sent on to another server (GAPS 23).
- Cipher output that is not returned as a new array is recorded: `doFinal` and `update` into
  the caller's array or `ByteBuffer`, and everything a `CipherOutputStream` passes on
  (`stream: true`, with `input` when encrypting). `Cipher.wrap` and `unwrap` give
  `crypto.key-wrap` and `crypto.key-unwrap` with the key, and their `cipher-init` mode is
  `wrap` or `unwrap` instead of `mode 3` and `mode 4` (GAPS 24).
- A call on a missing class that names a size and returns an NIO buffer, such as LWJGL's
  `MemoryUtil.memAlloc(n)`, gives a zeroed buffer of that size instead of null. Client mods
  that load a font or an image this way stopped with a `NullPointerException`.
- Kotlin's reflection library reads the annotations of the sample's classes, as Kotlin mods do
  for each module they register, when `kotlin-reflect` is on the class path. For it,
  `ClassValue` is simulated (a sample's subclass of it ended in a `NullPointerException`),
  `Method.invoke` works on an annotation, a lambda and a proxy of the sample's own interfaces
  (it threw `AbstractMethodError`), and `Class` answers `getEnclosingMethod`,
  `getEnclosingConstructor`, `isSealed` and the canonical name of a nested class.
- The report shows where the cause of an uncaught exception was thrown. `runs[].detail` gave
  frames for the outermost exception only, so a run stopped by a failed static initialiser
  named the initialiser but not the code that failed. Each cause now has its own frames, and
  for `NoClassDefFoundError: Could not initialize class` the first failure of that class is
  given as the cause.
- A class whose superclass initialiser failed cannot be used, as on a real JVM. The emulator
  left it half-initialised and ran it. On the Java 17 profile and later,
  `Could not initialize class` errors carry the cause a JVM of that version gives.
- `Thread.interrupt()` works, and uncaught-exception handlers run (GAPS 15 and 31). The
  interrupt status is kept for each guest thread: `isInterrupted()` and `interrupted()`
  report it, and a thread in `sleep`, `wait`, `join`, `BlockingQueue.take`/`put`/`poll`/`offer`,
  `Lock.lockInterruptibly`/`tryLock`, `Future.get`, `CountDownLatch.await`,
  `Semaphore.acquire`, a `Condition` wait or `awaitTermination` leaves it with
  `InterruptedException`; `LockSupport.park` returns. `ExecutorService.shutdownNow` withdraws
  the tasks that have not begun and interrupts the running ones, `Future.cancel(true)`
  interrupts its task, and `awaitTermination` waits for the pool's tasks. Before, a worker
  loop on `while (!Thread.currentThread().isInterrupted())` never ended and a stop signal
  never arrived. When a guest thread dies of an exception, its own handler, else its thread
  group's `uncaughtException` (a sample's subclass may override it), else the default handler
  runs on that thread, as on a JVM; so does the default handler when the entry point itself
  ends with an exception, and a task given to `execute` (not `submit`) reaches it too. A
  crash handler that reports or relaunches is now observed. Handlers are emulator state and
  never set on a real thread; what a handler throws is recorded as `thread.handler-threw`.
  Also as on a JVM: `wait` and `notify` without the monitor throw
  `IllegalMonitorStateException`, `Thread.holdsLock` answers truthfully, a second `start()`
  throws `IllegalThreadStateException`, a thread that joins itself or the main thread waits,
  and `get()` on a cancelled future throws `CancellationException`. `DifferentialTest`
  (`guest/ThreadSignals`) and scenario `crash-handler`.
- Switches with patterns compiled for Java 21 and later run (GAPS 40): type patterns, record
  patterns, guards, `case null` and enum constants among patterns. Their call sites
  (`SwitchBootstraps.typeSwitch` and `enumSwitch`) are linked by the emulator itself; an enum
  constant is compared by class and name, so nothing is resolved through the analysis JVM and
  no enum is initialised early. Before, the first such switch threw `BootstrapMethodError`
  and the method's logic was lost, which affects everything built for Java 21, current
  Minecraft mods included. `ModernJdkTest` compiles its fixture itself, so the test is
  skipped on Java 17.
- `sun.misc.Unsafe` is simulated (GAPS 38, and the Unsafe part of 59). Field offsets are
  tokens for fields of the sample's own classes, instance and static; `get*`, `put*`,
  `compareAndSwap*`, `getAndAdd*` and `getAndSet*` act on those fields and on arrays (base
  offset 16 plus index scale, bounds checked; a `byte[]` can be read as wider values,
  little-endian); `allocateMemory` and its relatives work on made-up addresses backed by the
  emulator's own byte arrays (64 MB at most); `allocateInstance` makes an object of a sample
  class without running a constructor; `throwException` throws; `addressSize` is 8 and
  `pageSize` 4096. The real Unsafe is never obtained or called. An access the simulation
  has no place for (a field of a JDK object such as the inside of a `String`, an offset that
  is no field or element, memory nobody allocated, an instance of a JDK class) is a
  `gap.unsupported` event answered with zero or null. Before, every call was a placeholder:
  reads gave 0, writes did nothing and `allocateInstance` gave null. New events
  `reflect.unsafe-field`, `reflect.unsafe-allocate`, `reflect.unsafe-throw` and
  `reflect.unsafe-memory`. `ModernJdkTest`.
- An entry point of `type: method` that is given no value for a parameter whose class is the
  sample's own gets an object, not `null`: built with the class's no-argument constructor, or
  a placeholder if it has none or that fails. Only a class found nowhere got a placeholder
  before, so an event handler run as an entry point ended at once when its event class was in
  the sample ("Parameter specified as non-null is null", the check compiled Kotlin starts a
  method with). The `lifecycle.entry` event names the objects made up this way in the new field
  `supplied`. An entry point can no longer be given `null` for such a parameter. Scenario
  `event-handler-entry`.
- The sample's default charset is the simulated machine's, not the analysis computer's
  (GAPS 11). It is `file.encoding` from `environment.properties` if set, else windows-1252 on
  Windows and UTF-8 on Linux, and UTF-8 on Windows too when the advertised Java is 18 or
  later. `new String(bytes)`, `getBytes()`, `Charset.defaultCharset()`, readers, writers,
  print streams, scanners and formatters made without a charset, `FileReader`/`FileWriter`,
  `ByteArrayOutputStream.toString()`, the one-argument `URLEncoder`/`URLDecoder` calls, and
  the output of simulated commands all use it, as do sample classes that extend one of these
  JDK classes. Before, they used the host's UTF-8, so a string obfuscator that round-trips
  bytes of 0x80 and above through `new String(bytes)` gave garbage instead of the server
  address. Line endings follow `line.separator` as well: `println`, `%n`,
  `BufferedWriter.newLine`, `Properties.store` and `printStackTrace` write CR LF on the
  Windows machine, so a dropped `.bat` file has the size and hash of a real run's.
  `Files.readAllLines` and the other `java.nio.file.Files` calls stay UTF-8, as on a JVM.
  Scenario `legacy-text`.
- Reflection reads the generic signatures of the sample's own classes (GAPS 14):
  `getGenericSuperclass`, `getGenericInterfaces`, `getGenericType`, `getGenericReturnType`,
  `getGenericParameterTypes`, `getGenericExceptionTypes` and `getTypeParameters` answer with
  parameterized types, type variables, wildcards and generic arrays that print and compare
  as the JDK's do. Before, they gave the raw class, so the
  `(ParameterizedType) getClass().getGenericSuperclass()` of Gson's `TypeToken` and its
  relatives threw `ClassCastException` and a bundled JSON parser stopped before the sample's
  configuration was read. `getExceptionTypes` now lists the `throws` clause. The policy gains
  five interfaces of `java.lang.reflect` that only describe types. Scenario `typed-config`.
- NIO client connections are simulated (GAPS 44). `SocketChannel`, in blocking and
  non-blocking mode, `Selector` and `AsynchronousSocketChannel` are backed by the simulated
  socket, so the connection, the bytes each way and the responses from `network.sockets`
  rules are in the report as for a `Socket`. Before, the channel was a placeholder: nothing
  connected, `write` returned 0 and the selector's key set was null. No real channel,
  selector or provider is created: the three `open` calls are stubs, the simulations have no
  provider, and the simulated selector refuses any channel but a simulated one
  (`SafetyTest`). Server, datagram and pipe channels stay blocked. The policy gains
  `java.net.SocketOption` and `StandardSocketOptions`, which are names for options and
  nothing more. Scenario `nio-rat`.
- An error thrown by the task of `CompletableFuture.supplyAsync` or `runAsync`, such as a
  class whose initialiser failed (`ExceptionInInitializerError`, `NoClassDefFoundError`),
  now fails the future, as on a JVM, where it escaped from the `supplyAsync` call itself and
  took down the code that started the task. A mod that starts work this way on one thread and
  then completes a future another thread waits for left that thread waiting for ever, and the
  run ended `blocked` with "Future.join would block forever". Only exceptions were caught
  before. The emulator's own errors (an `EmulationAbort` ending the run) still pass through.
  `DifferentialTest` (`guest/AsyncFailures`).
- A file the sample wrote and marked with `deleteOnExit` is saved under `dropped/` again.
  Since `System.exit` began to carry out those deletions, the file was gone before the report
  was written, and a dropper that marks its payload this way as it starts it (Adwind) left
  no payload to analyse.
- Five gaps from `docs/GAPS.md`, the ones samples meet most often, and their entries are gone
  from that list:
  - The NIO download idiom, `out.getChannel().transferFrom(Channels.newChannel(url.openStream()), 0, Long.MAX_VALUE)`,
    dropped an empty file. `Channels.newChannel` now wraps the sample's stream and
    `transferFrom` copies until the stream ends. `FileChannel.open` and `Files.newByteChannel`
    open the virtual file with `CREATE`, `CREATE_NEW`, `APPEND` and `TRUNCATE_EXISTING` as a
    real disk reads them. What is written through such a channel is a `file.write` event when
    the channel is closed or the run ends, so encryption in place is seen; until then the
    file on the virtual disk, and any other channel on it, still shows the old content.
  - `Files.walkFileTree`, `newDirectoryStream` (plain, glob and filter), `find`, `walk` with a
    depth, `readAttributes`, `getAttribute`, `getLastModifiedTime`, `getOwner`, `getFileStore`,
    `getFileAttributeView` and `getPosixFilePermissions` work over the virtual disk. A
    visitor is called as the JDK's walker calls it, and a folder it skips is not listed.
  - `policy.blocked` and `policy.phantom-call` events carry the call's `arguments`: the
    address given to `Desktop.browse`, the text for the clipboard, values written through
    `Preferences`, a script for a script engine. A member is reported once per argument
    list, for at most eight lists.
  - `crypto.cipher-init` has the IV when the cipher chose it or it came as
    `AlgorithmParameters` or a ChaCha20 spec, with `tagBits` and `counter`;
    `crypto.cipher-aad` is new; `crypto.cipher-output` of an encrypting cipher has `input`,
    the plaintext.
  - Built-in commands are answered when written as samples write them: with `2>nul`, `>nul`
    or `2>&1`, chained with `&` and `&&`, wrapped in `sh -c` on Linux. `reg query` answers
    for the machine GUID, the Windows version key and the BIOS and processor descriptions;
    PowerShell for one property of a WMI class, an environment variable and the programs
    already known. `id -u`, `id -un`, `find /c`, `chcp` and `wmic logicaldisk get name` are
    answered as the real programs answer.
- Run-time annotations on the sample's own classes can be read: `Class.getAnnotation`,
  `getDeclaredAnnotation`, `isAnnotationPresent`, `getAnnotations` and
  `getDeclaredAnnotations`. Each answered "none", so a client mod whose module base class reads
  its subclass's annotation for the module's name (and throws without one) died at start-up
  with its own "Error <module>". The annotation's members give the values written in the class
  file or the annotation type's defaults, of every kind (primitives, strings, classes, enum
  constants, nested annotations, arrays), made only when asked for. `@Inherited` and
  class-file-only retention behave as on a JVM. A JDK annotation type on a sample class
  (`@Deprecated`) is reported present, but its object is not built: `getAnnotation` gives
  `null` and `getAnnotations` leaves it out, each with a gap event. Annotations on methods,
  fields and parameters are still not read (gap 39 in `docs/GAPS.md`). `DifferentialTest`
  (`guest/Annotated`) and scenario `limitation-jdk-annotation`.
- A `jar:` link to an archive on a web server (`jar:http://host/stage.jar!/entry`, also as a
  `URLClassLoader` URL) was neither fetched nor recorded, and a sample holding a file at the
  same entry path was handed its own file. The new option `network.remoteJars` decides what
  such a link does. `off`, the default: nothing is fetched, the attempt is recorded once for
  each archive as `net.remote-jar`, and the sample gets a refused connection. `ask`: the run
  waits and asks, once for each archive address. `on`: fetched without asking. The archive
  is unpacked once by its SHA-256, saved under `loaded-archives/`, and an entry is read from
  it only. This was entry 12 of `docs/GAPS.md`.
- **A fetch can be a real download, the first time the tool can use the real network, and
  only when you turn it on.** If a `network.http` rule matches the archive's address the
  archive comes from the rule and nothing is sent. Otherwise it is downloaded from the
  server the sample named (`net.real-download`). The download is made by a helper process,
  so the process interpreting the sample still never opens a connection; it sends plain GET
  requests with no data from the run, refuses this computer and private networks, follows
  at most 5 checked redirects, and stops at 64 MB or 60 seconds. One run makes at most 16
  real downloads. The address goes to the helper on its input, not its command line, a name
  keeps the addresses it had when checked, and an IPv6 address standing for an IPv4 one
  (6to4, NAT64, Teredo) is judged by the address inside it. `network.mode: offline`
  rules it out. An isolated run (`scripts/run-isolated.sh`, the desktop app's isolation)
  has no network, so a download fails there and the report says so. `docs/CONFIG.md` has
  the full list.
- Under `ask` the question goes to the person at the terminal, to the program driving the
  run (`question` records in the event stream, answered with `allow N` or `deny N` on
  `--control stdin`), or to the desktop app's Running screen, and says whether yes means a
  real download. The time limit does not run while a question waits. A run with nobody to
  ask, and a run in Windows Sandbox (whose input carries only `stop`; the app passes
  `--no-questions`), fetches nothing and says so.
- The eight findings the audit of 13 December left for later (they are gone from
  `docs/GAPS.md`):
  - The connection of a `jar:` URL is a `java.net.JarURLConnection`, so the usual way to find
    or open the running jar, `((JarURLConnection) url.openConnection()).getJarFile()`, works
    where the cast threw `ClassCastException`. `getManifest`, `getJarEntry`, the attributes
    and the whole-archive form `jar:...!/` work too. The archive is opened from the virtual
    disk, or, if the sample has deleted its file, from what was loaded from it; the
    connection never opens the archive's own URL. A `jar:` URL whose archive is remote is
    still not fetched (entry 12 of `docs/GAPS.md`, narrowed to that).
  - A sample given as a directory of classes is a directory on the virtual disk and its
    resources have `file:` URLs, as on a JVM started with `-cp directory`. They were `jar:`
    URLs into the directory, and the directory was an empty file. Its code source ends in a
    slash, and `File.toURI()` of any directory does, as the JDK's.
  - A directory is found as a resource (`getResource("assets/")`, with or without the
    slash) where the place really has it: a jar that holds an entry for the directory, a
    directory of classes. In a jar it reads as nothing; in a directory, and through any
    `file:` URL that names a directory, as the names in it, one to a line.
  - `findResource` and `findResources` answer from the loader's own places only: a
    `URLClassLoader` the sample made from its own URLs, the application loader from the
    class path, any other loader nothing. `getResource` still asks everywhere. The
    `resource.locate` event of a `find` names the `loader`.
  - `instanceof`, `checkcast`, `new Foo[n]` and `new Foo[n][m]` on a missing class record
    `gap.missing-class`, and code that catches `NoClassDefFoundError` around them gets the
    error (`class.absent`), as for every other reference. As on a JVM, a test or cast of
    `null` does not look for the class. The answer is kept on the instruction until more
    classes are defined, so a loop does not repeat the search.
  - A value written to a field inherited from a missing superclass is read back; the field
    always read as zero.
  - `Enum.valueOf(Missing.class, name)` is the call `Missing.valueOf(name)` is
    (`gap.missing-class`, `policy.phantom-call`) where it threw `IllegalArgumentException`,
    and both give the object that reading the constant gives.
  - A constructor looked up on the class object of a missing class (`getConstructor`,
    `getDeclaredConstructor`) is found, and making an instance through it gives a placeholder
    by the missing-class rule, as `newInstance()` on the class object does. It threw
    `NoSuchMethodException`.

  Scenario `missing-class-uses`; `ResourcePlacesTest`, whose expected lines are a real JVM's.
- Four gaps from `docs/GAPS.md`, each with a fixture and a scenario that failed before:
  - `System.getenv(name)` ignores case on the Windows profile, as Windows does, so
    `getenv("AppData")` and `getenv("temp")` answer. The map from `System.getenv()` keeps its
    exact keys, which is also what Windows does.
  - `System.exit` runs the registered shutdown hooks, as the `(shutdown hooks)` run, and then
    removes files marked with `File.deleteOnExit` (`file.delete` with `via: deleteOnExit`).
    Self-deletion and relaunch code is often put there and was not seen. Threads still waiting
    when exit is called do not run on, unless a hook waits for one of them, and then only
    until the hooks have finished. `Runtime.halt` skips both, and its `system.exit` event
    says `via: Runtime.halt`. An exit called inside a hook ends that hook only.
    `Runtime.removeShutdownHook` removes the hook and answers whether it was registered.
  - A `SHA1PRNG` seeded before anything is drawn from it gives the bytes a real JVM gives, so a
    key made with `KeyGenerator.init(128, seededRandom)` from a password is the real key and
    what was encrypted with it decrypts. The new `crypto.random-seed` event shows the seed.
    This holds for `SecureRandom.getInstance("SHA1PRNG")` on every profile and for
    `new SecureRandom()` and `new SecureRandom(seed)` on the Windows Java 8 profile, the cases
    in which a real JVM's output follows from the seed alone.
  - `HttpURLConnection.connect()` no longer sends the request. A body written after it is part
    of the `net.http` event and is saved under `network/`. A connection that is opened and
    never asked for its response is reported at the end of the run with
    `result: connected, request never sent`, or `connected, request sent, response never read`
    when the sample chose a streaming mode, in which the body leaves as it is written.
    `getOutputStream()` opens the connection as `connect()` does, and setting a request header
    after either is refused with `IllegalStateException: Already connected`, as on a real JVM.
  - `SecureRandom.getAlgorithm()` gives the name a real JVM gives (`NativePRNG` for
    `new SecureRandom()` on the Linux profile, `DRBG` on Windows with Java 9 or later, the
    name asked for after `getInstance`) where it always said `SHA1PRNG`.
- An exception's causes and suppressed exceptions get a trace the sample may read, as its top
  already did. They kept the analysis JVM's own: the emulator's frames, the reflection
  machinery, and the module version of the real JDK (`21.0.x` beside an advertised `1.8.0`).
- A JDK exception whose message names one of the emulator's classes (a cast or a sort that met
  a placeholder) is shown to the sample with `java.lang.Object` in its place. A placeholder
  printed by the sample reads `pkg.Type@hash`, as an object of that class would; reports still
  mark it `phantom:`. A stub's own `NullPointerException` no longer carries the analysis JVM's
  description of the emulator's variables.
- An array the analysis JVM has no room for is the sample's `OutOfMemoryError`; it ended the
  run as `internal-error`.
- Missing classes, further: a call on a placeholder that returns one of the JDK's container
  types (`List`, `Set`, `Map`, `Iterator`, `Optional`, `Stream`) gives an empty one, not
  `null`; one that returns the placeholder's own type gives another placeholder up to 64 deep
  and then `null`, so a fluent builder works and a walk to a root ends; a static field keeps
  its value (an enum constant read twice is the same object, a write is read back, an array
  field is an array) and a write to one is a gap, not a policy event; a field inherited from a
  missing superclass reads as zero where it was `null` and a false `gap.invalid-bytecode`;
  the types of the sample's own members (`getReturnType`, `getParameterTypes`, `getType`,
  `getInterfaces`) are class objects for missing classes too, not `null`; an array literal or
  static write in code that catches `NoClassDefFoundError` gets the error.
- Class-path entries are on the virtual disk where their URLs say they are, so `File`,
  `JarFile` and NIO find what `getResource` names. A missing class-path entry is a
  configuration error (exit 2), an entry listed twice (or the sample listed again) is one
  place. `new URL(jarUrl, "/entry")` keeps the archive, as the JDK's jar handler does. A
  resource of a jar behind a loader the sample made is found before any class is loaded from
  it, and the same archive mounted under many URLs is unpacked once.
- The class literal of a missing class (`ldc`, as in `new EnumMap<>(EquipmentSlot.class)`)
  always threw `NoClassDefFoundError`, unlike every other reference to a missing class, which
  becomes a placeholder. A mod that named a game class this way in a module's constructor died
  at start-up, with no `gap.missing-class` to say why. The literal now follows the same rule:
  the error where the code catches `NoClassDefFoundError` around it (`class.absent`),
  otherwise `gap.missing-class` and a class object that has the missing class's name and
  nothing else: two literals of it are the same object, it works as a map key, prints its
  name and lists no methods. A JDK collection that needs the real class (`EnumMap`,
  `EnumSet.noneOf`) cannot be built from it; that is a `gap.unsupported` and the result is a
  placeholder. `Missing[].class` is `Object[]`'s class object, and now also records
  `gap.missing-class`. The error's message now names the class as a JVM does, with slashes.
  Scenario `missing-class-literal`.
- A read of a static field of a missing class (an enum constant, most often) is a
  `gap.missing-class` and a placeholder, as a call on the class is. It was reported as
  `policy.blocked`, so under `policy.onBlocked: throw` or `abort` it threw or ended the run
  where a call on the same class did not.
- A JDK method that cannot be called with what the sample gave it (a stand-in where the JDK
  needs the real thing; `gap.unsupported ... not callable`) returns a placeholder of its
  declared type, as a constructor in that position already did, instead of `null`. Plain
  values (strings, numbers, classes) and arrays are as before.
- A cast that fails inside a stub on one of the emulator's own objects no longer shows the
  sample a message naming the emulator's classes; the `gap.stub-exception` event keeps it.
- A call into a class the analysis does not have now returns an array, never `null`, where it
  returns one. Such a call is most often a game enum's `values()` (Minecraft's `Direction`, for
  example), and a mod that looped over the constants, read their length or switched on one
  died at start-up with a `NullPointerException` that a real game never throws. An array of a
  type that is itself missing holds one placeholder constant, so a loop runs once and the
  table javac builds for an enum `switch` stays in bounds; any other array is empty. That
  constant answers its own array-returning calls with an empty array, so a walk over a tree of
  them ends after one step. Every constant of a missing enum has ordinal 0, so which branch
  of a `switch` runs is the emulator's choice. Calls that policy refuses still return `null`.
  Scenario `missing-game-enum`.
- `ServiceLoader` is simulated instead of refused. Refusing it gave the sample `null`, so a
  library that finds its back end this way failed to initialise: SLF4J 1.8 and later went into
  its failed state ("org.slf4j.LoggerFactory in failed state") and took the sample's entry point
  down with the first logger. Providers now come from the sample's
  `META-INF/services/<service>` files and are built by the interpreter. Each is checked as a
  real loader checks it before any of its code runs (it exists, is a subtype of the service, is
  public and has a public no-argument constructor), and a failed check or a failing
  constructor gives the sample a `ServiceConfigurationError` with the JDK's message and cause;
  with no provider, SLF4J falls back to its no-operation logger. Only classes of the sample or
  its class path can be providers: a JDK class named in a service file is passed over, as a
  real loader passes over a class of a named module. The new event `class.service-loader`
  names the service and the providers found, once per service and provider list. The files
  of the sample and of every class-path jar are read, the sample's first, so a back end that
  ships in its own jar is found.
- `ClassLoader.getResources` (and `getSystemResources`, `findResources`) lists a resource once
  for each place that has it, the sample's first, then the class path's in order, then
  archives a loader fetched, and each URL opens its own place's copy. Only the first was
  listed, so a library that enumerates a file every jar brings (a plug-in list, a manifest, a
  service file it parses itself) saw one jar. A class-path archive appears to the sample as a
  file beside it, by file name, and a class-path directory as a directory beside it (`file:`
  URLs); the path on the analysis machine is not shown. Two entries with one file name are
  told apart (`lib2/name`). A `jar:` URL into a known archive that has no such entry finds
  nothing, where it was answered from another archive. An archive that repeats an entry name
  counts once, however often: one made of a few hundred thousand repeats would otherwise have
  kept the tool busy for minutes before the run's limits applied. Every resource URL the
  emulator hands out is on a handler that JDK code cannot open or resolve.
- A root directory as a `classpath` entry is a configuration error (exit 2).
- A library that tests for an optional class by catching `NoClassDefFoundError` gets that
  error, as on a real JVM, instead of a placeholder. SLF4J 1.7 looks for its binder
  (`org.slf4j.impl.StaticLoggerBinder`) this way: with the placeholder it failed to
  initialise, and now it prints its "no binder" warning and uses the no-operation logger.
  This applies only where the method making the reference has a handler for
  `NoClassDefFoundError` or `LinkageError` around it; everywhere else a missing class is a
  placeholder and a `gap.missing-class`, as before. The new event `class.absent` names the
  class and the method that was prepared for it.
- `ReferenceQueue.remove` waits in virtual time instead of being refused. A cleaner thread
  (JNA's, among others) that polls its queue with a timeout got `null` at once, so its loop ran
  without time passing until the wall-clock limit ended the whole run. The timed form now counts
  as a sleep, so such a loop ends on the sleep budget (`thread.stopped`, `SLEEP_BUDGET`); the
  untimed form waits for the other threads and ends the task when it would wait for ever. The
  emulator never collects garbage, so only a reference the sample enqueues itself arrives.
- A commit on a branch with a pull request ran the desktop app's workflow twice, once for
  the push and once for the pull request; it now runs once. A newer commit cancels the run of
  the one before it, except on main.
- CI's Maven cache went stale without anyone noticing: two plugins the build runs had no
  version in `pom.xml`, so they followed the CI image's Maven while the cache key followed
  `pom.xml`, and every job downloaded them from Maven Central (which at times answered 429 and
  failed the job). Both are pinned now, and each workflow has a cache of its own.
- `--json` output is UTF-8 on every system. It was printed in the platform's charset, so where
  no locale is set (as under `scripts/run-isolated.sh`) every non-ASCII character of a report
  on standard output became `?`. `report.json` in the output folder was not affected.
- Native bridge: boxed arguments reach native code. JNA's dispatcher reads each `Boolean`,
  `Byte`, `Character`, `Short`, `Integer`, `Long`, `Float` and `Double` it passes on through
  the box's private `value` field, which the bridge could not read ("no host field
  java/lang/Long.value"), so native code saw 0 for every one. Native code that tries to
  change a box is refused and reported, since the JDK shares cached boxes.
- Native bridge: `float` and `double` values cross the bridge. The helper addressed the XMM
  registers by a name the CPU emulator does not know, so every floating-point argument, result
  and field value silently became 0.
- `clone()` on an array works whatever class the bytecode names. Kotlin, older compilers and
  code shrinkers write `java/lang/Object.clone` for it, which stopped with a gap; OkHttp's
  `Headers.of` is one place this happens.
- Native bridge: native methods with more than four arguments (counting `JNIEnv` and the class
  or object) read their fifth and later arguments from the wrong stack slots, because the CPU
  emulator lays out stack arguments without the Windows x64 shadow space. JNA's
  `Native.invokeXxx(Function, long, int, Object[])` therefore saw a wrong `Object[]` ("Argument
  is not an array"). The helper now places them where Windows code expects them. Native code
  asking for the length of something that is not an array is reported (gap
  `native-bridge-not-an-array`) and answered as an empty array, instead of failing the helper.
- A loop that records nothing no longer runs silently until the time limit. After 100 million
  silent instructions (or half of the new `limits.maxSilentInstructions`, default 500 million)
  a `lifecycle.silent-loop` event says where the guest is looping; at the limit, only that task
  is ended (outcome `silent-loop`) and the rest of the run carries on. Every run limit's message
  now also says where the guest was when it stopped.
- `clone()` now works on every guest object. A class that implements `Cloneable` or extends a
  JDK class used to stop with a gap, because the call went to the JDK's `Object.clone()`,
  which is protected and native. The copy now also has fields of its own; before, a JDK
  `clone()` such as `ArrayList`'s gave the copy the original's guest fields. A class that is
  not `Cloneable` gets `CloneNotSupportedException` naming the class, as on a real JVM.
- `AtomicReferenceFieldUpdater`, `AtomicIntegerFieldUpdater` and `AtomicLongFieldUpdater` work
  on the sample's own fields (event `reflect.field-updater`). Making one checks what the JDK
  checks, with the same exceptions: a missing field, a field the caller may not access, the
  wrong type, a field that is not volatile, or a static field. `getClass()` names the JDK's
  own implementation classes.
- An `http:` URL now gives a plain `HttpURLConnection`; it used to give an
  `HttpsURLConnection`.
- Renaming a directory in the virtual file system now moves its contents; the `file.rename`
  event gains `entriesMoved`.
- A directory sample's `META-INF/MANIFEST.MF` `Main-Class` is now honoured by `run`, as
  `inspect` already did. `inspect` and `run` now read samples with the same code.
- Malformed `network.defaultAddress`, `network.localAddress`, `network.dns` values or
  `network.macAddress` now stop the run up front as a config error (exit code 2) instead of an
  internal error part way, and `javabyte validate` lists them. So do `processors`,
  `memoryMegabytes`, `screenWidth`, `screenHeight` and `processId` of 0 or less.
- Native bridge: a failing JNI callback no longer leaves the helper out of step. New gap
  events `native-bridge-callback-failed`, `native-bridge-stopped` and
  `array-region-size-mismatch`; `jni-handler-failed` now names the JNI function.
- Plugins and the trace file are closed even when loading the sample fails.
- Plugin hooks with action `trace` no longer skip the method, and unknown actions are rejected.
  Native-handler patterns accept `?`, as config hooks do.
- Dynamic-constant bootstrap methods declared with varargs now link.
- `file:` URLs keep `+` as a plus sign.

### Desktop app and Windows add-on
- On Linux each analysis also runs in its own mount namespace, which hides the Unix sockets of
  host services (D-Bus, systemd-resolved, nscd, Avahi, CUPS, X11, Wayland, Docker). A network
  namespace alone does not.
- The app opens only a sample the person chose with the picker, a drop or the command line,
  and never touches remote (UNC) paths, including those named in opened reports.
- Settings from report folders, imports and presets no longer carry
  `plugins.native-bridge.python`, and before a run whose settings name a program for the
  native bridge the app asks, showing its path.
- Run endings always include the tool's full error output, including the sandbox add-on's
  reason for an isolation failure. A run being ended is first asked to stop and given time to
  tidy up.
- Windows sandbox add-on: each AppContainer run uses its own container, deleted afterwards.
  Grants are journalled, so a forced end is undone by the next run. Write access no longer
  includes changing permissions. Job-object failures stop the run. Paths with non-ASCII
  letters, trailing backslashes or a `%` in the sample's name now work in Windows Sandbox.
  Stop no longer leaves the helper waiting for ever, and leftover staged samples are deleted.
- The window-sealing test now covers the packaging overlays merged into shipped builds.
- The egress test now fails when its fake network is incomplete, instead of passing.
- `scripts/run-isolated.sh` runs the jar of the `pom.xml` version, never an older one left in
  `target/`, and the GUI CI takes the jar name from `version.sh`.
- Code: the preference changes and the isolation question are shared between the app and the
  screens, and the Report, Tools and Settings tabs share one tab-list component. No change in
  behaviour.

### Docs
- `docs/GAPS.md`: the gaps a differential gap hunt found (the same harmless program on a real
  JVM and through the emulator), each checked by a second reviewer, with what an analyst
  loses, the evidence, a size and a fix. A work list, kept current by removing an entry in the
  change that fixes it.
- docs/CONFIG.md describes every option, with the validation rules.
- docs/DESIGN.md describes the two entry points to the JDK, the objects made inert for JDK
  code, the DNS backstop and the virtual clock.
- AGENTS.md lists the new events; docs/TESTING.md the new test classes and scenarios.
- The Linux isolation wording, the GUI status, the Windows Sandbox notes and the phase plans
  are brought up to date.

### Added
- `blockers[]` in the report: for each entry point, task or static initialiser that ended early
  (sleep budget, silent loop, a wait that never ends, a spent limit, an uncaught exception),
  where it was, why in a sentence, and where possible a config fragment to paste into the next
  run. The reason is worked out from what the emulator had to make up shortly before: a task
  handed to a placeholder, a placeholder's null or zero, a file that is not there, an empty web
  reply.
- `interventions[]` in the report: the overrides that took effect, with counts, so that a
  finding can name them. The text summary shows both.
- Hook action `run-argument`: runs the `Runnable`, `Callable`, `Supplier` or `Consumer` a
  method was given instead of the method. For work handed to a class that is missing. The new
  key `hooks[].argument` chooses the argument.
- A hook can name the class a placeholder stands for, or the sample's class whose missing
  superclass has the method, whatever class the call names.
- "Steering a run" in `AGENTS.md`. Tests: `SteeringTest`.
- `java.net.http.HttpClient` is simulated. `newHttpClient()` and `newBuilder()` give a client
  answered by the same `network.http` rules as `HttpURLConnection`, and each request is a
  `net.http` event with its method, URL, headers and body. Requests, body publishers and body
  handlers are the JDK's own (text, bytes, streams, a handler written by the sample). Their
  file variants use the virtual disk: `BodyHandlers.ofFile` and `ofFileDownload` save the
  response as a `file.write` event with its bytes under `dropped/`, which is how a dropper
  using this client saves its payload, and `BodyPublishers.ofFile` sends a virtual file.
  `sendAsync` answers at once. WebSocket is not simulated and is
  reported as `gap.unsupported`. Samples that moved from `HttpURLConnection` to this client
  showed no requests at all before; the RuneLite agent in the corpus now shows both of its
  requests with the token header it sends.
- A constructor can be an entry point: `type: method` with `method: '<init>'`. A Forge mod
  class does its work in a constructor the framework calls, so there was no method to name.
  An entry-point parameter with no value whose class is missing from the sample, the
  classpath and the JDK is now a placeholder that records calls, where it used to be null and
  ended the run at the first use.
- Java 21 thread builders: `Thread.ofVirtual()`, `Thread.ofPlatform()` (`name`, `start`,
  `unstarted`, `factory` and the settings) and `Thread.startVirtualThread`. Their threads run on
  the scheduler like any other; `thread.start` says whether a thread is `virtual`. Samples built
  for Java 21 start their workers this way, and before, those workers never ran.
- `SocketFactory.getDefault()` gives simulated sockets, and `TrustManagerFactory` gives a trust
  manager that accepts every certificate without reading the certificate store from disk.
  OkHttp needs both before its first request; before, its requests never reached the
  simulation.
- Events `crypto.key-derivation` (password, salt, iterations and the derived key of PBKDF2 and
  other password-based keys), `crypto.digest` and `crypto.mac` (input and result of a hash or
  MAC, all updates together). `crypto.cipher-init` gives the salt and iteration count of a
  password-based cipher, and `crypto.cipher-output` also shows blocks returned by
  `Cipher.update`, marked `partial`. A password that is not plain text is also given as hex
  of its characters (`passwordUtf16`), since such a password cannot be written out as text.
- The text summary lists cipher keys, keys derived from passwords and cipher output; before,
  they were only in `report.json`. The desktop app's report has a "Keys it used" list for the
  same reason.
- Data read through a `CipherInputStream` is recorded as one `crypto.cipher-output` event
  marked `stream`, also when a JDK reader is wrapped around the stream. Before, a payload
  decrypted this way did not appear in the report at all.
- Hashes, MACs and partial cipher output together get a quarter of
  `limits.maxEventsPerCategory`; `crypto.not-recorded` marks where they stop. A sample that
  stretches its key by hashing thousands of times no longer fills the category before the key
  is used.
- `trace.previewLength` (default 2000) sets how much of a value an event shows.
- Windows sandbox add-on, a separate download: each analysis runs with no network, in an
  AppContainer (every edition, the default) or in a fresh Windows Sandbox (Pro and up, chosen in
  Preferences). The Running screen shows Windows Sandbox starting; if it cannot start, the app
  says why and asks before using an AppContainer instead. See docs/gui/WINDOWS-SANDBOX.md.
- Desktop app, phase 6 (accessibility): checks for the WCAG 2.2 criteria axe does not test, run
  on every screen in CI; a manual audit script for NVDA and Orca (docs/gui/PHASE6-AUDIT.md); an
  accessibility statement (docs/ACCESSIBILITY.md), and where to report problems, in Preferences.
- Desktop app: a Tools screen with the built-in policy and every option with its default, each
  searchable.
- `javabyte policy --json`: each rule of the built-in policy with its effect (allow or block),
  section and the explanation written above it.
- JavaByte is free software under the GNU General Public License, version 3 or later (LICENSE).
  The installers carry the licence beside the app, and Preferences says so.
- Desktop app, phase 5: installers. MSI and portable zip for Windows, .deb and AppImage for
  Linux, each with its own Java runtime, in a standard edition and one with the native bridge.
  On Linux each analysis runs with no network (the .deb adds the AppArmor permission Ubuntu
  24.04 needs; otherwise the app asks first). Preferences for the output folder, the Java
  runtime and isolation. "Open with" for .jar files without taking them over. A new icon.
  `--self-check`. Tagging a version builds a draft release with checksums, signed when a key is
  stored. See docs/INSTALL.md and docs/gui/PHASE5-PLAN.md.
- The `native-bridge` plugin's default Python can be set with `JAVABYTE_BRIDGE_PYTHON`.
- Desktop app, phase 4: the full report. Limits and gaps with what to try next, the files a run
  saved (viewed as text, hex or bytecode; saved as AES password zips, or as is behind a
  warning), the settings used with Run again with changes, filtering events by action and
  going to an event number, comparing any two analyses, and opening reports made on the
  command line. See docs/gui/PHASE4-PLAN.md.
- `javabyte disasm FILE [--class NAME]`: a class file, or one class in a jar, as readable
  instructions. It only parses; damaged classes give a clean error (exit code 2).
- Desktop app, phase 3: a Settings screen for every option, with forms built from the tool's
  schema and the same settings as YAML (comments kept), problems shown at their fields, nine
  presets for common next steps plus saved presets, import, export and copy as command line.
  All app text now comes from translatable resource files. See docs/gui/PHASE3-PLAN.md.
- `schema --json` lists plugins with their descriptions and settings
  (`EmulatorPlugin.description()` and `settings()`).
- Desktop app (`gui/`), phase 2: open a sample (picker, drag and drop, or on the command
  line), see what it is and choose where to start, watch and stop the analysis, and read the
  report's summary, indicators and events. Recent analyses can be reopened. See
  docs/gui/PHASE2.md.
- `run --events jsonl`: the run as JSON lines on standard output while it happens (start,
  event, progress, entry, finish; `streamVersion` 1).
- `run --progress`: progress about every half second, in the stream or on standard error.
- `run --control stdin` and Ctrl+C: stop a run early with outcome `stopped`, exit code 0, and
  the report still written. `RunControl` and `RunListener` offer the same to Java callers.
- `javabyte validate`: every config problem at once, each with its exact key, with suggestions
  for misspelt keys.
- `javabyte schema`: every config option with type, default, allowed values and description,
  from `@ConfigDoc` annotations that are now the single source for option descriptions.
- A full test suite, described in docs/TESTING.md: declarative scenarios for simulated and
  real malware, limit and limitation scenarios, generated-bytecode differential tests, contract
  tests for config, commands and the report, seeded fuzzing, and coverage reporting.
- `environment.randomSeed`: random numbers the sample does not seed itself are now repeatable.
  Set it to `null` for real entropy.
- `summary.eventsDropped` in the report, listing categories that hit the event cap.
- Event `gap.invalid-bytecode`: code a JVM verifier would reject now ends as the sample's own
  `VerifyError` instead of an emulator failure.
- `scripts/fetch-corpus.py` downloads the samples the real-malware tests use.
- Reflection on nested classes (`getEnclosingClass`, `getDeclaredClasses`, `isMemberClass`
  and related), `Proxy.isProxyClass` and `getInvocationHandler` for sample-defined interfaces,
  and `RandomAccessFile`'s binary read and write methods.
- Optional `native-bridge` plugin: runs 64-bit Windows JNI libraries in a CPU emulator
  (Speakeasy and Unicorn) and reports their Windows API calls. See docs/NATIVE.md.
- `EmulatorPlugin.close()` and `NativeHandler.NOT_HANDLED` for plugin authors.
- `EnumMap`, `EnumSet` and other JDK enum utilities work with enums defined by the sample.
- Dynamic proxies for interfaces defined by the sample.
- `schemaVersion` in the report.
- Config validation for rule patterns and numeric limits.
- Size cap on archive entries, against decompression bombs.
- Package documentation, contributing guide, CI workflow.

### Changed
- `crypto.cipher-output` previews show up to `trace.previewLength` bytes (2000 by default)
  instead of 512, so a decrypted configuration usually appears whole. Byte arrays in
  `trace.log` and call arguments show 64 bytes instead of 24: a 256-bit key is no longer cut.
- Desktop app code: every public item documented, large modules split by job, and clippy run
  in CI with warnings as errors. No change in behaviour.
- `trace.log` is flushed after every event, so a killed run keeps its trace.
- Config errors name list items by position (`network.http[2].url`), and a config with several
  problems reports all of them.
- `environment.clockStart` must be an ISO-8601 time; this used to fail only when the run began.
- `new Date()`, `Calendar.getInstance()` and the `java.time` `now()` methods follow the virtual
  clock. They used to read the real clock, which disagreed with `System.currentTimeMillis`
  after a simulated sleep.
- A damaged archive is read as far as possible and the damage reported, instead of failing.
- Deleting a directory that still has contents fails, as on a real disk.
- Config errors about a value's type name the key. `inspect` and `init` return exit code 2 for
  a missing sample.
- `System.load` and `System.loadLibrary` now fail with `UnsatisfiedLinkError` when the library
  is not on the virtual disk, as a JVM would. Libraries that unpack their own native code
  depend on that failure.
- A guest thread that can never be woken now ends with outcome `blocked` (was `sleep-budget`).
- Generated shell classes mirror the sample's class hierarchy.
- Dependencies: ASM 9.11.1, Jackson 2.23.0, picocli 4.7.7, JUnit 5.14.4.
- The tool version comes from `pom.xml` only.

### Fixed
- A run no longer fails at the end, with no report, when an event holds half of a surrogate
  pair (a string an obfuscator built from arbitrary char values). The trace was written by a
  strict UTF-8 writer, which refused it. In the trace and the text summary such a char is now
  shown as a `\uXXXX` escape like other characters that cannot be shown, and in `report.json`
  and the event stream it is written as the JSON escape, so a reader gets back the exact
  string. Found on a SilentNet sample.
  The desktop app reads such an escape as the text of the escape itself: its JSON reader
  refuses half a pair outright, so without this the app could not open that report at all.
  `inspect --json` and the other `--json` outputs escape it the same way.
- Desktop app: "Reset to default", "Move up", "Move down" and "Choose…" are now named starting
  with their visible words, so voice control can press them (WCAG 2.5.3). The Tools tables can
  be scrolled by keyboard at large text sizes.
- Saved-file paths in the report (`artifacts`, `requestBodyFile`) use `/` on every system;
  on Windows they used `\\`, which broke reading a report made on another system.
- Writing without end to one open file exhausted memory before `limits.maxWrittenBytes` applied.
- Method handles invoked with `byte`, `short`, `char` or `boolean` arguments failed.
- An exception inside `CompletableFuture.supplyAsync` or `runAsync` escaped to the caller.
- `toString()` on a proxy for a sample-defined interface did not reach the invocation handler.
- `toString()` inherited from a JDK class printed an internal class name for sample classes.
- `Enum.compareTo` failed between enum constants that have bodies.
- A sample lambda could not receive emulator stand-ins (such as a method mirror) as arguments.
- Dropped files were lost when a run ended by hard timeout.

## 0.1.0

First version.

- Bytecode interpreter with a deny-by-default JDK allow-list.
- Simulated files, network (HTTP, sockets, TLS), processes and class loading, including
  run-time class definition.
- Interleaved guest threads with monitors and `wait`/`notify`.
- YAML/JSON configuration, JSON report, command-line tool, plugin interface.
- Native library description and native-method handlers.
- Tested against six malware families; differential, escape and structural test suites.
