package dev.javabyte;

import dev.javabyte.config.ConfigLoader.ConfigException;
import dev.javabyte.config.EmulatorConfig;
import dev.javabyte.model.ClassRepository;
import dev.javabyte.model.GuestClass;
import dev.javabyte.model.GuestMethod;
import dev.javabyte.plugin.EmulatorPlugin;
import dev.javabyte.report.Artifacts;
import dev.javabyte.report.EventLog;
import dev.javabyte.report.Report;
import dev.javabyte.stubs.BuiltinStubs;
import dev.javabyte.vm.EmulationAbort;
import dev.javabyte.vm.GuestThrow;
import dev.javabyte.vm.InvocationRouter;
import dev.javabyte.vm.Scheduler;
import dev.javabyte.vm.Values;
import dev.javabyte.vm.VirtualMachine;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.jar.Manifest;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Runs one emulation from a config and produces a {@link Report}. This is the programmatic
 * entry point; the command-line tool is a thin wrapper around it.
 */
public final class Emulator {

    /**
     * Host stack for the emulator thread. The interpreter recurses once per guest call, and
     * obfuscated code nests deeply, so the default thread stack would overflow long before the
     * guest's own call-depth limit is reached.
     */
    private static final long EMULATOR_STACK_BYTES = 1L << 30;

    /** Extra time the emulator thread is given to notice cancellation before it is abandoned. */
    private static final long CANCEL_GRACE_MILLIS = 5_000;

    private Emulator() {}

    /**
     * @param outputDirectory where the trace, report and artifacts are written; null keeps
     *                        everything in memory (used by tests)
     */
    public static Report run(EmulatorConfig config, Path outputDirectory) throws IOException {
        return run(config, outputDirectory, new RunControl());
    }

    /**
     * Runs with a control, through which the caller watches the run live and can stop it.
     *
     * @param control used for this run only
     */
    public static Report run(EmulatorConfig config, Path outputDirectory, RunControl control) throws IOException {
        try {
            return runControlled(config, outputDirectory, control);
        } finally {
            control.markFinished();
        }
    }

    private static Report runControlled(EmulatorConfig config, Path outputDirectory, RunControl control) throws IOException {
        if (config.sample == null) {
            throw new ConfigException("No sample given: set 'sample' in the config or pass it on the command line");
        }
        Path samplePath = Path.of(config.sample);
        if (!Files.exists(samplePath)) {
            throw new ConfigException("Sample not found: " + samplePath);
        }
        Writer trace = null;
        if (outputDirectory != null) {
            Files.createDirectories(outputDirectory);
            trace = Files.newBufferedWriter(outputDirectory.resolve("trace.log"), StandardCharsets.UTF_8);
        }
        // Declared before the try so that a failure part way through installing plugins, or
        // while loading the sample, still closes the plugins installed so far.
        List<EmulatorPlugin> installed = new ArrayList<>();
        EventLog events = null;
        try {
            events = new EventLog(config.limits.maxEventsPerCategory, trace);
            VirtualMachine vm = new VirtualMachine(config, events, new Artifacts(outputDirectory, config.limits.maxWrittenBytes));
            control.attach(vm);
            BuiltinStubs.install(vm);
            for (EmulatorPlugin plugin : ServiceLoader.load(EmulatorPlugin.class)) {
                if (config.plugins.containsKey(plugin.id())) {
                    Map<String, Object> settings = config.plugins.get(plugin.id());
                    plugin.install(vm, settings == null ? Map.of() : settings);
                    installed.add(plugin);
                    events.add("lifecycle", "plugin-installed", "id", plugin.id());
                }
            }

            byte[] sampleBytes = Files.isDirectory(samplePath) ? new byte[0] : Files.readAllBytes(samplePath);
            Manifest manifest = loadSample(vm.classes, samplePath, sampleBytes, "sample");
            java.util.Set<String> taken = new java.util.HashSet<>();
            taken.add(samplePath.getFileName().toString().toLowerCase(java.util.Locale.ROOT));
            java.util.Set<Path> listed = new java.util.HashSet<>();
            listed.add(samplePath.toAbsolutePath().normalize());
            Map<String, Path> besideSample = new LinkedHashMap<>();
            for (String extra : config.classpath) {
                Path extraPath = Path.of(extra);
                if (!Files.exists(extraPath)) {
                    throw new ConfigException("classpath: " + extra + " does not exist");
                }
                if (!listed.add(extraPath.toAbsolutePath().normalize())) {
                    continue; // listed twice, or the sample itself: one place, as on a real class path
                }
                boolean directory = Files.isDirectory(extraPath);
                String name = nameBesideSample(extraPath, taken);
                loadSample(vm.classes, extraPath, directory ? new byte[0] : Files.readAllBytes(extraPath), "classpath",
                        new ClassRepository.Source(directory ? ClassRepository.SourceKind.DIRECTORY : ClassRepository.SourceKind.ARCHIVE, name));
                besideSample.put(name, extraPath);
            }
            boolean sampleDirectory = Files.isDirectory(samplePath);
            vm.env.initialise(samplePath.getFileName().toString(), sampleDirectory ? null : sampleBytes);
            if (sampleDirectory) {
                // A directory of classes is a directory on the virtual disk, with its files in
                // it, as a class-path directory is: a real loader names them by file: URLs.
                mountDirectory(vm.env.files, vm.env.samplePath(), samplePath);
            }
            for (Map.Entry<String, Path> entry : besideSample.entrySet()) {
                mountBesideSample(vm, entry.getKey(), entry.getValue());
            }

            String mainClass = manifest == null ? null : manifest.getMainAttributes().getValue("Main-Class");
            Report report = new Report(config, samplePath, sampleBytes, mainClass, vm);
            report.setRunListener(control::entryFinished);
            control.started(report);
            List<EmulatorConfig.EntryPoint> entries = config.entryPoints;
            if (entries.isEmpty()) {
                entries = List.of(new EmulatorConfig.EntryPoint());
            }

            List<EmulatorConfig.EntryPoint> plan = entries;
            Thread emulatorThread = new Thread(null, () -> runAll(vm, plan, mainClass, report, control),
                    "javabyte-emulator", EMULATOR_STACK_BYTES);
            // A daemon thread cannot keep the tool alive if guest-driven JDK code blocks forever.
            emulatorThread.setDaemon(true);
            emulatorThread.start();
            boolean stopped = false;
            try {
                // Waits in short steps so that a stop request is acted on even while the sample is
                // stuck inside a JDK call, where the emulator thread cannot notice it.
                long deadline = System.nanoTime() + config.limits.timeoutSeconds * 1_000_000_000L;
                // Time spent waiting for a person to answer a question is not the sample's.
                while (emulatorThread.isAlive() && System.nanoTime() < deadline + control.waitedNanos() && !control.stopRequested()) {
                    emulatorThread.join(100);
                }
                if (emulatorThread.isAlive()) {
                    stopped = control.stopRequested();
                    vm.cancel(stopped ? EmulationAbort.Reason.STOPPED : EmulationAbort.Reason.TIMEOUT);
                    emulatorThread.join(CANCEL_GRACE_MILLIS);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (emulatorThread.isAlive()) {
                // The thread is not at an instruction boundary, so it must be inside a real JDK call.
                report.addRun("(run)", stopped ? "stopped" : "timeout",
                        (stopped ? "stopped while blocked in host call " : "emulator thread blocked in host call ") + vm.hostCallInProgress(), 0);
            }
            control.finalProgress();
            try {
                // Also done after a hard timeout: the stuck thread is parked inside the JDK, and
                // losing every dropped file would throw away the evidence gathered so far.
                finish(vm, config);
            } catch (RuntimeException e) {
                vm.events.add("gap", "finish-failed", "error", e.toString());
            }
            // Closed before the report is completed, so that a failure to close is in the report.
            closePlugins(installed, events);
            report.complete();
            if (outputDirectory != null) {
                report.writeJson(outputDirectory.resolve("report.json"));
            }
            events.flush();
            if (trace != null) {
                Writer finished = trace;
                trace = null;
                finished.close();
            }
            return report;
        } finally {
            // Only reached with work left to do when the run failed before its report was
            // written, for example on a classpath entry that is not a jar.
            closePlugins(installed, events);
            if (trace != null) {
                try {
                    trace.close();
                } catch (IOException ignored) {
                    // The run has already failed; that failure is the one worth reporting.
                }
            }
        }
    }

    /**
     * Closes every installed plugin and empties the list, so a second call does nothing. A plugin
     * that fails to close is recorded as a gap and does not stop the others from closing.
     *
     * @param events where failures are recorded; null if the event log was never created
     */
    private static void closePlugins(List<EmulatorPlugin> installed, EventLog events) {
        for (EmulatorPlugin plugin : installed) {
            try {
                plugin.close();
            } catch (RuntimeException e) {
                if (events != null) {
                    events.add("gap", "plugin-close-failed", "id", plugin.id(), "error", e.toString());
                }
            }
        }
        installed.clear();
    }

    /**
     * Collects what is only known once execution has stopped: unflushed file output, open
     * sockets, input written to launched processes but never flushed, calls other threads
     * tried to make into guest code, and dropped files.
     */
    private static void finish(VirtualMachine vm, EmulatorConfig config) {
        vm.env.files.commitOpenStreams();
        vm.env.network.reportOpenSockets();
        vm.env.reportProcessInput();
        vm.indy.reportForeignCalls();
        if (config.output.dumpDroppedFiles) {
            vm.env.files.guestFiles().forEach(node -> vm.artifacts.saveDropped(node.path, node.data));
        }
        if (vm.artifacts.skipped() > 0) {
            vm.events.add("gap", "artifacts-not-saved", "count", vm.artifacts.skipped(),
                    "detail", "limits.maxWrittenBytes was reached for files saved during the run (defined classes, "
                            + "network payloads, process input, libraries); the events still carry their hashes");
        }
        for (String failure : vm.classes.unparseable()) {
            vm.events.add("gap", "unparseable-class", "detail", failure);
        }
    }

    // ------------------------------------------------------------------ loading

    /**
     * Adds a jar, a class file or a directory of classes to a class repository. This is the one
     * definition of what counts as a sample, so that {@code run} and {@code inspect} agree on it.
     *
     * <p>A directory is read as an unpacked jar: every {@code .class} file under it becomes a
     * class, every file becomes a resource, and {@code META-INF/MANIFEST.MF} (in any letter case,
     * as Windows would find it) supplies the manifest, so that its Main-Class is honoured.
     *
     * @param bytes  the file's content; ignored for a directory
     * @param origin where the classes came from, as the report names it ({@code sample}, {@code classpath})
     * @return the manifest, or null if there is none
     * @throws ConfigException if the path is neither an archive, a class file nor a directory
     */
    public static Manifest loadSample(ClassRepository repository, Path path, byte[] bytes, String origin) throws IOException {
        return loadSample(repository, path, bytes, origin, ClassRepository.Source.SAMPLE);
    }

    /**
     * The name a class-path entry has for the sample: its file name, as a file or directory
     * beside the sample. Where it is on this machine is never shown. Two entries with one file
     * name (or one named like the sample) would otherwise be one place to the sample, so the
     * later one goes into a directory of its own, {@code lib2/name}, {@code lib3/name}.
     *
     * @param taken names given out so far, in lower case; this one is added
     */
    private static String nameBesideSample(Path entry, java.util.Set<String> taken) {
        Path file = entry.toAbsolutePath().normalize().getFileName();
        if (file == null) {
            // A root directory: it has no name, and reading all of it is never what was meant.
            throw new ConfigException("classpath: " + entry + " is a root directory, not a library");
        }
        String base = file.toString();
        String name = base;
        for (int n = 2; !taken.add(name.toLowerCase(java.util.Locale.ROOT)); n++) {
            name = "lib" + n + '/' + base;
        }
        return name;
    }

    /**
     * Puts a class-path entry on the virtual disk where its resource URLs say it is, so that
     * the sample finds the same thing whether it opens the URL, turns it into a {@code File}
     * or opens the archive as a {@code JarFile}. The files are part of the machine, like the
     * sample itself: not something the sample wrote.
     *
     * @param name the entry's name beside the sample, from {@link #nameBesideSample}
     */
    private static void mountBesideSample(VirtualMachine vm, String name, Path entry) throws IOException {
        dev.javabyte.env.VirtualFileSystem disk = vm.env.files;
        String place = disk.parent(disk.absolute(vm.env.samplePath()));
        for (String part : name.split("/")) {
            place = disk.join(place, part);
        }
        if (!Files.isDirectory(entry)) {
            disk.addFile(place, Files.readAllBytes(entry));
            return;
        }
        mountDirectory(disk, place, entry);
    }

    /** Puts a directory of the analysis machine, with everything in it, at a place on the virtual disk. */
    private static void mountDirectory(dev.javabyte.env.VirtualFileSystem disk, String place, Path directory) throws IOException {
        disk.addDirectory(place);
        try (Stream<Path> files = Files.walk(directory)) {
            for (Path file : (Iterable<Path>) files.filter(found -> !found.equals(directory)).sorted()::iterator) {
                String at = place;
                for (Path part : directory.relativize(file)) {
                    at = disk.join(at, part.toString());
                }
                if (Files.isDirectory(file)) {
                    disk.addDirectory(at);
                } else if (Files.isRegularFile(file)) {
                    disk.addFile(at, Files.readAllBytes(file));
                }
            }
        }
    }

    /**
     * Loads a sample or class-path entry, as {@link #loadSample(ClassRepository, Path, byte[], String)}.
     *
     * @param source the place its resources are at, as the sample is to see it
     */
    static Manifest loadSample(ClassRepository repository, Path path, byte[] bytes, String origin,
            ClassRepository.Source source) throws IOException {
        if (Files.isDirectory(path)) {
            Manifest manifest = null;
            if (source.kind() == ClassRepository.SourceKind.SAMPLE) {
                repository.sampleIsDirectory();
            }
            try (Stream<Path> files = Files.walk(path)) {
                for (Path file : (Iterable<Path>) files.filter(found -> !found.equals(path)).sorted()::iterator) {
                    String relative = path.relativize(file).toString().replace('\\', '/');
                    if (Files.isDirectory(file)) {
                        // A loader finds a directory as a resource too (getResource("assets/")).
                        repository.addDirectory(relative, source);
                        continue;
                    }
                    if (!Files.isRegularFile(file)) {
                        continue;
                    }
                    byte[] data = Files.readAllBytes(file);
                    if (relative.endsWith(".class")) {
                        repository.addClassBytes(relative.substring(0, relative.length() - ".class".length()), data, origin);
                    }
                    repository.addResource(relative, data, source);
                    if (relative.equalsIgnoreCase("META-INF/MANIFEST.MF")) {
                        manifest = new Manifest(new ByteArrayInputStream(data));
                    }
                }
            }
            return manifest;
        }
        if (isArchive(bytes)) {
            return repository.addArchive(bytes, origin, source);
        }
        if (!isClassFile(bytes)) {
            throw new ConfigException(path + " is neither a jar/zip archive nor a class file");
        }
        repository.addClassFile(bytes, origin);
        return null;
    }

    /** True if the bytes start like a zip archive (a jar is one), with room for more than the signature. */
    public static boolean isArchive(byte[] bytes) {
        return bytes.length > 3 && bytes[0] == 'P' && bytes[1] == 'K';
    }

    /** True if the bytes start with the class file signature {@code 0xCAFE}. */
    public static boolean isClassFile(byte[] bytes) {
        return bytes.length > 3 && (bytes[0] & 0xFF) == 0xCA && (bytes[1] & 0xFF) == 0xFE;
    }

    // ------------------------------------------------------------------ execution

    /** Body of the emulator thread: runs each entry point, then everything it left queued. */
    private static void runAll(VirtualMachine vm, List<EmulatorConfig.EntryPoint> entries, String mainClass, Report report,
            RunControl control) {
        vm.bindToCurrentThread();
        try {
            boolean stopped = false;
            for (EmulatorConfig.EntryPoint entry : entries) {
                if (stopped) {
                    break;
                }
                control.entryStarted(entryLabel(entry, mainClass));
                stopped = runEntry(vm, entry, mainClass, report);
            }
            // System.exit stops the entry points but not the hooks: self-deletion and relaunch
            // code is often put there. Runtime.halt, a limit or a stop request skip them.
            boolean exited = stopped && vm.scheduler.exitRequested;
            if (!stopped || exited) {
                boolean hooksStopped = vm.config.threads.runShutdownHooks
                        && guarded(vm, report, "(shutdown hooks)", vm.scheduler::runShutdownHooks);
                if (!hooksStopped) {
                    vm.env.files.deleteMarkedOnExit();
                }
            }
        } finally {
            vm.scheduler.shutdown();
            vm.unbind();
        }
    }

    /**
     * The name of an entry point, as both progress records and the report's run labels use it.
     * It is defined only here, so that the two always match and the GUI can pair them.
     */
    private static String entryLabel(EmulatorConfig.EntryPoint entry, String mainClass) {
        if ("clinit-sweep".equals(entry.type)) {
            return "clinit-sweep";
        }
        String className = entry.className != null ? entry.className : mainClass;
        return className == null ? "main" : className + '.' + ("main".equals(entry.type) ? "main" : entry.method);
    }

    /** @return true if the whole run must stop (exit, limit or internal error) */
    private static boolean runEntry(VirtualMachine vm, EmulatorConfig.EntryPoint entry, String mainClass, Report report) {
        vm.scheduler.beginEntry();
        if ("clinit-sweep".equals(entry.type)) {
            return guarded(vm, report, entryLabel(entry, mainClass), () -> sweepInitialisers(vm, entry));
        }
        String className = entry.className != null ? entry.className : mainClass;
        if (className == null) {
            report.addRun("main", "no-entry-point",
                    "The sample has no Main-Class. Set entryPoints[].class; candidates: " + mainCandidates(vm), 0);
            return false;
        }
        String label = entryLabel(entry, mainClass);
        boolean stopped = guarded(vm, report, label, () -> invokeEntry(vm, entry, className.replace('.', '/')));
        if (!stopped) {
            // Threads and timers the entry point started run once it has returned, like a JVM
            // that stays alive while non-daemon threads exist.
            stopped = guarded(vm, report, label + " (queued tasks)", vm.scheduler::drain);
        }
        return stopped;
    }

    /**
     * The value for an entry-point parameter the config gives no value for.
     *
     * <p>A parameter whose class is the sample's own, or exists nowhere (not in the sample, not
     * on the classpath, not in the JDK), is something a framework would have passed in: an
     * event, an event bus, a mod container. Null would end the run at the first use, or at the
     * null check that compiled Kotlin starts every method with. So a class of the sample's is
     * built with its no-argument constructor, as the receiver is, and its own code runs. One
     * that cannot be built that way, or is nowhere, gets a placeholder, which records what is
     * asked of it. Everything else is zero or null: a made-up JDK value (a string, a list)
     * would look like one the sample was really given.
     *
     * @param supplied a line is added for each object made up here, for the report
     */
    private static Object valueNotGiven(VirtualMachine vm, Type type, int index, List<String> supplied) {
        if (type.getSort() != Type.OBJECT) {
            return InvocationRouter.configValue(null, type);
        }
        GuestClass cls = vm.classes.find(type.getInternalName());
        if (cls == null ? vm.host.findClass(type.getInternalName()) != null : cls.isAbsentJdkClass()) {
            return null;
        }
        boolean concrete = cls != null && (cls.node.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE)) == 0;
        if (concrete && cls.declared("<init>", "()V") != null) {
            try {
                Object built = vm.instantiate(cls.name, "()V", new Object[0]);
                supplied.add(index + ": built " + type.getClassName());
                return built;
            } catch (GuestThrow cannotBeBuilt) {
                // It needs the running framework. The entry point can still go on without it.
            }
        }
        supplied.add(index + ": placeholder " + type.getClassName());
        return new dev.javabyte.model.PhantomObject(type.getInternalName());
    }

    private static void invokeEntry(VirtualMachine vm, EmulatorConfig.EntryPoint entry, String className) {
        GuestClass cls = vm.classes.find(className);
        if (cls == null) {
            throw new ConfigException("Entry class not found in sample: " + className);
        }
        String methodName = "main".equals(entry.type) ? "main" : entry.method;
        String desc = "main".equals(entry.type) ? "([Ljava/lang/String;)V" : entry.descriptor;
        GuestMethod method = null;
        for (GuestMethod candidate : cls.declaredMethods()) {
            if (candidate.name.equals(methodName) && (desc == null || candidate.desc.equals(desc))) {
                if (method != null) {
                    throw new ConfigException(className + '.' + methodName + " is overloaded; set 'descriptor'");
                }
                method = candidate;
            }
        }
        if (method == null) {
            throw new ConfigException("Entry method not found: " + className + '.' + methodName + (desc == null ? "" : desc));
        }
        Object[] args = new Object[method.argTypes.length];
        List<String> supplied = new ArrayList<>();
        if ("main".equals(entry.type)) {
            args[0] = entry.args.stream().map(String::valueOf).toArray(String[]::new);
        } else {
            for (int i = 0; i < args.length; i++) {
                Object given = i < entry.args.size() ? entry.args.get(i) : null;
                args[i] = given == null ? valueNotGiven(vm, method.argTypes[i], i, supplied)
                        : InvocationRouter.configValue(given, method.argTypes[i]);
            }
        }
        if (supplied.isEmpty()) {
            vm.events.add("lifecycle", "entry", "method", method.id);
        } else {
            vm.events.add("lifecycle", "entry", "method", method.id, "supplied", String.join(", ", supplied));
        }
        if ("<init>".equals(methodName)) {
            // A constructor is the entry point where a framework builds the object itself and
            // calls nothing else by name: a Forge mod class, for one. Building it is the run.
            vm.instantiate(className, method.desc, args);
            return;
        }
        Object receiver = null;
        if (method.isStatic) {
            vm.ensureInitialised(cls);
        } else {
            receiver = vm.instantiate(className, "()V", new Object[0]);
        }
        Object result = vm.router.callGuest(method, receiver, args);
        if (method.returnType.getSort() != Type.VOID) {
            vm.events.add("lifecycle", "entry-result", "method", method.id, "value", Values.describe(result));
        }
    }

    /**
     * Runs every static initialiser. Each class is isolated: one failing initialiser is
     * reported and the sweep moves on, because the point is to harvest as many decrypted
     * strings as possible.
     */
    private static void sweepInitialisers(VirtualMachine vm, EmulatorConfig.EntryPoint entry) {
        List<Pattern> include = entry.include.stream().map(glob -> Pattern.compile(
                Pattern.quote(glob.replace('.', '/')).replace("*", "\\E.*\\Q"))).toList();
        for (String name : new ArrayList<>(vm.classes.classNames())) {
            if (!include.isEmpty() && include.stream().noneMatch(pattern -> pattern.matcher(name).matches())) {
                continue;
            }
            GuestClass cls = vm.classes.find(name);
            if (cls == null) {
                continue;
            }
            vm.scheduler.beginEntry();
            try {
                vm.ensureInitialised(cls);
            } catch (GuestThrow thrown) {
                vm.events.add("lifecycle", "initialiser-failed", "class", name, "exception", vm.types.nameOf(thrown.value),
                        "message", Scheduler.messageOf(thrown));
                vm.reportFailed("clinit-sweep", thrown.value);
            } catch (EmulationAbort abort) {
                if (!abort.reason.taskScoped) {
                    throw abort;
                }
                vm.events.add("lifecycle", "initialiser-stopped", "class", name, "reason", abort.getMessage());
                vm.reportStopped("clinit-sweep", abort);
            }
        }
    }

    /**
     * Runs one unit of guest work and classifies how it ended.
     *
     * @return true if the whole run must stop
     */
    private static boolean guarded(VirtualMachine vm, Report report, String label, Runnable work) {
        long before = vm.instructionCount();
        try {
            work.run();
            report.addRun(label, "completed", null, vm.instructionCount() - before);
            return false;
        } catch (GuestThrow thrown) {
            // An uncaught exception ends that thread of execution on a real JVM too.
            report.addRun(label, "uncaught-exception",
                    vm.types.nameOf(thrown.value) + ": " + Scheduler.messageOf(thrown) + traceOf(vm, thrown), vm.instructionCount() - before);
            vm.reportFailed(label, thrown.value);
            return dispatchUncaught(vm, report, label, thrown.value);
        } catch (EmulationAbort abort) {
            report.addRun(label, abort.reason.name().toLowerCase().replace('_', '-'), abort.detail, vm.instructionCount() - before);
            vm.reportStopped(label, abort);
            return !abort.reason.taskScoped;
        } catch (ConfigException e) {
            report.addRun(label, "config-error", e.getMessage(), 0);
            return true;
        } catch (RuntimeException | Error defect) {
            // A defect in the emulator, not behaviour of the sample. Keep everything gathered
            // so far and say so plainly, with the stack needed to fix it.
            StringWriter stack = new StringWriter();
            defect.printStackTrace(new PrintWriter(stack));
            report.addRun(label, "internal-error", "at guest " + vm.callerLocation() + "\n" + stack, vm.instructionCount() - before);
            return true;
        }
    }

    /**
     * Gives an exception that ended an entry point to the guest's uncaught-exception handlers
     * (a crash handler set with {@code Thread.setDefaultUncaughtExceptionHandler}), before the
     * queued tasks run, as a JVM calls them when its main thread dies.
     *
     * @return true if the whole run must stop
     */
    private static boolean dispatchUncaught(VirtualMachine vm, Report report, String label, Object thrown) {
        try {
            vm.scheduler.dispatchUncaught(thrown);
            return false;
        } catch (EmulationAbort abort) {
            report.addRun(label + " (uncaught-exception handler)", abort.reason.name().toLowerCase().replace('_', '-'), abort.detail, 0);
            return !abort.reason.taskScoped;
        } catch (RuntimeException | Error defect) {
            StringWriter stack = new StringWriter();
            defect.printStackTrace(new PrintWriter(stack));
            report.addRun(label + " (uncaught-exception handler)", "internal-error", "at guest " + vm.callerLocation() + "\n" + stack, 0);
            return true;
        }
    }

    /**
     * The top guest frames and the cause chain, each cause with its own frames: reflection and
     * failed class initialisers hide the real failure in a cause, and where that was thrown is
     * what tells an analyst where to look.
     */
    private static String traceOf(VirtualMachine vm, GuestThrow thrown) {
        if (!(thrown.value instanceof Throwable throwable)) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        appendFrames(text, throwable.getStackTrace(), new StackTraceElement[0]);
        Throwable above = throwable;
        for (int depth = 0; depth < 5; depth++) {
            Throwable failure = vm.initialisationFailure(above);
            Throwable cause = failure != null ? failure : above.getCause();
            if (cause == null) {
                break;
            }
            // getClass().getName() and getMessage() run guest code only for guest exception
            // classes, which is acceptable here: execution has already ended.
            text.append("\n  caused by ").append(cause.getClass().getName()).append(": ").append(cause.getMessage());
            appendFrames(text, cause.getStackTrace(), above.getStackTrace());
            above = cause;
        }
        return text.toString();
    }

    /** Up to eight frames of a trace, without the ones at its end that the exception above it already has. */
    private static void appendFrames(StringBuilder text, StackTraceElement[] trace, StackTraceElement[] above) {
        int own = trace.length;
        for (int i = above.length; own > 0 && i > 0 && trace[own - 1].equals(above[i - 1]); i--) {
            own--;
        }
        for (int i = 0; i < Math.min(own, 8); i++) {
            text.append("\n    at ").append(trace[i]);
        }
    }

    /** Names of classes declaring {@code public static void main(String[])}, to help pick an entry point. */
    public static List<String> mainCandidates(VirtualMachine vm) {
        return mainCandidates(vm.classes);
    }

    /**
     * Names of classes in a repository that declare {@code public static void main(String[])}.
     * Shared by the {@code no-entry-point} message and {@code inspect}, so both list the same classes.
     */
    public static List<String> mainCandidates(ClassRepository repository) {
        List<String> candidates = new ArrayList<>();
        for (String name : new ArrayList<>(repository.classNames())) {
            GuestClass cls = repository.find(name);
            if (cls != null && cls.declared("main", "([Ljava/lang/String;)V") != null) {
                candidates.add(name);
            }
        }
        return candidates;
    }
}
