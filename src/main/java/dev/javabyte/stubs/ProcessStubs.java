package dev.javabyte.stubs;

import dev.javabyte.config.EmulatorConfig;
import dev.javabyte.env.SimProcess;
import dev.javabyte.env.VirtualFileSystem;
import dev.javabyte.vm.VirtualMachine;
import java.io.IOException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Process creation. Nothing is ever launched: the command line is recorded and a
 * {@link SimProcess} with configured output is returned, so the sample continues as if the
 * command had run.
 *
 * <p>The output comes from the first matching {@code processes} rule in the config. Failing
 * that, common system commands ({@code whoami}, {@code tasklist}, {@code wmic} and others) are
 * answered by {@link BuiltInCommands} from the simulated machine, because a real Windows
 * machine never answers them with nothing. Anything else prints nothing and exits with 0. The
 * {@code process.exec} event's {@code matchedRule} says which of the three applied.
 *
 * <p>What a sample sets up on a {@code ProcessBuilder} first is honoured and reported: the
 * variables it adds to or removes from the child's environment, and where it sends the
 * child's output and takes its input. The builder is the JDK's own object, used only as a
 * holder of those settings; its {@code environment()} is never asked, because that would give
 * the sample the analysis machine's variables.
 */
final class ProcessStubs {

    private ProcessStubs() {}

    /**
     * The process id given to each simulated launch, per run. {@code SimProcess} itself does not
     * know its id, so {@code Process.pid()} is answered from here. The table is keyed weakly by
     * the run, so it goes away with the run.
     */
    private static final Map<VirtualMachine, Map<SimProcess, Long>> PIDS =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /**
     * The environment each {@code ProcessBuilder} of a run will give its child: one map per
     * builder, made from the simulated machine's variables when the sample first asks for it,
     * and the same map every time after, so what the sample puts there stays.
     */
    private static final Map<VirtualMachine, Map<ProcessBuilder, Map<String, String>>> ENVIRONMENTS =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /** Installs this class's stubs on the machine; called once per run from {@code BuiltinStubs}. */
    static void install(VirtualMachine vm) {
        vm.stubs.on("java/lang/ProcessBuilder", "start", ctx -> {
            ProcessBuilder builder = (ProcessBuilder) ctx.receiver;
            return launch(vm, builder.command(), builder.directory(), builder, null);
        });
        // The real method would expose the analysis machine's environment variables.
        vm.stubs.on("java/lang/ProcessBuilder", "environment", ctx -> ENVIRONMENTS
                .computeIfAbsent(vm, key -> java.util.Collections.synchronizedMap(new IdentityHashMap<>()))
                .computeIfAbsent((ProcessBuilder) ctx.receiver, key -> new LinkedHashMap<>(vm.env.variables)));
        vm.stubs.on("java/lang/ProcessBuilder", "startPipeline", ctx -> {
            List<Process> processes = new ArrayList<>();
            for (Object builder : (List<?>) ctx.arg(0)) {
                processes.add(launch(vm, ((ProcessBuilder) builder).command(), ((ProcessBuilder) builder).directory(),
                        (ProcessBuilder) builder, null));
            }
            return processes;
        });
        // A launched program's details are as closed to the sample as any other process's.
        vm.stubs.on("java/lang/Process", "info", ctx -> ctx.receiver instanceof SimProcess process
                ? ManagementStubs.bean(vm, ManagementStubs.Bean.PROCESS_INFO, pidOf(vm, process)) : ctx.proceed());
        // Each launched program has its own id, distinct from the sample's and from each other's.
        vm.stubs.on("java/lang/Process", "pid", ctx -> ctx.receiver instanceof SimProcess process
                ? pidOf(vm, process) : ctx.proceed());
        vm.stubs.on("java/lang/Process", "toHandle", ctx -> ctx.receiver instanceof SimProcess process
                ? ManagementStubs.bean(vm, ManagementStubs.Bean.PROCESS_HANDLE, pidOf(vm, process)) : ctx.proceed());
    }

    /** Handles all {@code Runtime.exec} overloads: (command[, envp[, dir]]) with a String or String[] command. */
    static Object exec(VirtualMachine vm, Object[] args) throws IOException {
        List<String> command = new ArrayList<>();
        if (args[0] instanceof String line) {
            command.add(line);
        } else if (args[0] instanceof Object[] parts) {
            for (Object part : parts) {
                command.add(String.valueOf(part));
            }
        }
        List<String> envp = null;
        if (args.length > 1 && args[1] instanceof Object[] variables) {
            envp = new ArrayList<>();
            for (Object variable : variables) {
                envp.add(String.valueOf(variable));
            }
        }
        return launch(vm, command, args.length > 2 ? args[2] : null, null, envp);
    }

    /**
     * Records one launch and returns the simulated process. The output comes from the first
     * matching rule, then from the built-in commands, then is empty. The process is registered
     * with the guest environment so that its standard input is reported at the end of the run.
     *
     * @param builder the {@code ProcessBuilder} started, whose environment and redirections apply; null for {@code Runtime.exec}
     * @param envp    the environment given to {@code Runtime.exec}, as {@code NAME=value} strings; null if none
     */
    private static SimProcess launch(VirtualMachine vm, List<String> command, Object directory, ProcessBuilder builder,
            List<String> envp) throws IOException {
        VirtualFileSystem fs = vm.env.files;
        String line = String.join(" ", command);
        // A child whose input file is missing, or whose output file cannot be written, never
        // starts, as on a real machine.
        ProcessBuilder.Redirect from = builder == null ? null : builder.redirectInput();
        ProcessBuilder.Redirect out = builder == null ? null : builder.redirectOutput();
        ProcessBuilder.Redirect err = builder == null ? null : builder.redirectError();
        byte[] input = null;
        if (from != null && from.type() == ProcessBuilder.Redirect.Type.READ) {
            input = fs.read(from.file().getPath());
            if (input == null) {
                throw cannotRun(command, from.file().getPath()
                        + (fs.isWindows() ? " (The system cannot find the file specified)" : " (No such file or directory)"));
            }
        }
        for (ProcessBuilder.Redirect to : new ProcessBuilder.Redirect[] {out, err}) {
            String path = to == null || to.file() == null ? null : to.file().getPath();
            if (path != null && (fs.isDirectory(path) || fs.isReadOnly(path))) {
                throw cannotRun(command, path + (fs.isWindows() ? " (Access is denied)"
                        : fs.isDirectory(path) ? " (Is a directory)" : " (Permission denied)"));
            }
        }
        EmulatorConfig.ProcessRule matched = null;
        for (EmulatorConfig.ProcessRule rule : vm.config.processes) {
            if (rule.command != null && Pattern.compile(rule.command).matcher(line).find()) {
                matched = rule;
                break;
            }
        }
        long pid = vm.env.machine.nextChildPid();
        BuiltInCommands.Answer builtIn = matched == null && vm.config.environment.builtInCommands
                ? BuiltInCommands.answer(vm, command, pid) : null;
        String source = matched != null ? matched.command
                : builtIn != null ? "built-in:" + builtIn.command() : "none (empty output, exit 0)";
        String stdout = matched != null ? matched.stdout : builtIn != null ? builtIn.stdout() : "";
        String stderr = matched != null ? matched.stderr : builtIn != null ? builtIn.stderr() : "";
        int exitCode = matched != null ? matched.exitCode : builtIn != null ? builtIn.exitCode() : 0;

        Map<String, String> changed = new LinkedHashMap<>();
        List<String> removed = new ArrayList<>();
        environmentChanges(vm, builder, changed, removed);
        boolean merged = builder != null && builder.redirectErrorStream();
        vm.events.add("process", "exec", "command", line, "argv", command.size() > 1 ? new ArrayList<>(command) : null,
                "directory", directory == null ? null : directory.toString(), "pid", pid, "matchedRule", source,
                "environment", changed.isEmpty() ? null : changed, "environmentRemoved", removed.isEmpty() ? null : removed,
                "envp", envp, "stdin", describe(from), "stdout", describe(out), "stderr", merged ? "stdout" : describe(err));

        if (merged) {
            stdout += stderr;
            stderr = "";
        }
        java.nio.charset.Charset charset = vm.env.defaultCharset();
        stdout = redirected(vm, out, stdout, charset, vm.env.stdout);
        stderr = redirected(vm, err, stderr, charset, vm.env.stderr);
        // What the sample writes to the process's standard input is reported as process.stdin
        // events; input it never flushed is reported when the run ends (Emulator.finish).
        SimProcess process = new SimProcess(stdout, stderr, exitCode, line, vm.events, vm.artifacts, charset);
        if (input != null && input.length > 0) {
            // The file's content is what the child reads: reported as input the sample wrote.
            process.getOutputStream().write(input);
            process.getOutputStream().flush();
        }
        vm.env.addProcess(process);
        PIDS.computeIfAbsent(vm, key -> new IdentityHashMap<>()).put(process, pid);
        return process;
    }

    /**
     * What the sample changed in a builder's environment, compared with the simulated
     * machine's variables. A builder whose environment was never asked for has no changes.
     */
    private static void environmentChanges(VirtualMachine vm, ProcessBuilder builder, Map<String, String> changed,
            List<String> removed) {
        Map<ProcessBuilder, Map<String, String>> ofRun = ENVIRONMENTS.get(vm);
        Map<?, ?> environment = builder == null || ofRun == null ? null : ofRun.get(builder);
        if (environment == null) {
            return;
        }
        // The sample can put anything in the map, whatever its declared types.
        for (Map.Entry<?, ?> entry : environment.entrySet()) {
            String name = String.valueOf(entry.getKey());
            String value = String.valueOf(entry.getValue());
            if (!value.equals(vm.env.variables.get(name))) {
                changed.put(name, value);
            }
        }
        for (String name : vm.env.variables.keySet()) {
            if (!environment.containsKey(name)) {
                removed.add(name);
            }
        }
    }

    /** The failure of {@code ProcessBuilder.start} when a file the child was to use cannot be opened. */
    private static IOException cannotRun(List<String> command, String reason) {
        return new IOException("Cannot run program \"" + (command.isEmpty() ? "" : command.get(0)) + "\": " + reason,
                new java.io.FileNotFoundException(reason));
    }

    /** How a redirection appears in the {@code process.exec} event; null for the usual pipe to the sample. */
    private static String describe(ProcessBuilder.Redirect redirect) {
        if (redirect == null || redirect.type() == ProcessBuilder.Redirect.Type.PIPE) {
            return null;
        }
        return switch (redirect.type()) {
            case INHERIT -> "inherit";
            case APPEND -> "append:" + redirect.file().getPath();
            default -> redirect.file() == null ? redirect.toString() : redirect.file().getPath();
        };
    }

    /**
     * Sends a child's output where the builder said: to a file on the virtual disk, written or
     * appended to with a {@code file.write} event, or to the sample's own console.
     *
     * @return what is left for the sample to read from the process: all of it for a pipe, nothing otherwise
     */
    private static String redirected(VirtualMachine vm, ProcessBuilder.Redirect redirect, String text,
            java.nio.charset.Charset charset, java.io.PrintStream console) {
        if (redirect == null || redirect.type() == ProcessBuilder.Redirect.Type.PIPE) {
            return text;
        }
        if (redirect.type() == ProcessBuilder.Redirect.Type.INHERIT) {
            if (!text.isEmpty()) {
                console.print(text.endsWith("\n") ? text : text + "\n");
            }
        } else if (redirect.file() != null) {
            VirtualFileSystem fs = vm.env.files;
            String path = redirect.file().getPath();
            java.io.ByteArrayOutputStream content = new java.io.ByteArrayOutputStream();
            if (redirect.type() == ProcessBuilder.Redirect.Type.APPEND && fs.isFile(path)) {
                content.writeBytes(fs.node(path).data);
            }
            content.writeBytes(text.getBytes(charset));
            fs.write(path, content.toByteArray());
        }
        return "";
    }

    /** The id assigned at launch; a process this run did not launch gets the next free one. */
    private static long pidOf(VirtualMachine vm, SimProcess process) {
        return PIDS.computeIfAbsent(vm, key -> new IdentityHashMap<>())
                .computeIfAbsent(process, key -> vm.env.machine.nextChildPid());
    }
}
