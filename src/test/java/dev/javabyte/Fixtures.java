package dev.javabyte;

import dev.javabyte.config.EmulatorConfig;
import dev.javabyte.report.Event;
import dev.javabyte.report.Report;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Stream;

/** Helpers that package compiled test fixtures as sample jars and run them in the emulator. */
final class Fixtures {

    private Fixtures() {}

    /** Bytes of a compiled test class, read as data from the test output directory. */
    static byte[] classBytes(Class<?> cls) throws IOException {
        try (InputStream in = cls.getResourceAsStream('/' + cls.getName().replace('.', '/') + ".class")) {
            return in.readAllBytes();
        }
    }

    /**
     * Builds a jar holding the given classes with their nested classes, plus extra resources.
     * The first class becomes the Main-Class.
     */
    static Path jar(Path directory, Map<String, byte[]> resources, Class<?>... classes) throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(Attributes.Name.MAIN_CLASS, classes[0].getName());
        Path jar = directory.resolve(classes[0].getSimpleName().toLowerCase() + ".jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar), manifest)) {
            for (Class<?> cls : classes) {
                Path classFile = Path.of(cls.getProtectionDomain().getCodeSource().getLocation().getPath())
                        .resolve(cls.getName().replace('.', '/') + ".class");
                String prefix = cls.getSimpleName();
                try (Stream<Path> siblings = Files.list(classFile.getParent())) {
                    for (Path file : (Iterable<Path>) siblings::iterator) {
                        String name = file.getFileName().toString();
                        if (name.equals(prefix + ".class") || name.startsWith(prefix + "$")) {
                            out.putNextEntry(new JarEntry(cls.getPackageName().replace('.', '/') + '/' + name));
                            out.write(Files.readAllBytes(file));
                            out.closeEntry();
                        }
                    }
                }
            }
            for (Map.Entry<String, byte[]> resource : resources.entrySet()) {
                out.putNextEntry(new JarEntry(resource.getKey()));
                out.write(resource.getValue());
                out.closeEntry();
            }
        }
        return jar;
    }

    static EmulatorConfig config(Path sample) {
        EmulatorConfig config = new EmulatorConfig();
        config.sample = sample.toString();
        config.limits.timeoutSeconds = 60;
        return config;
    }

    static Report run(EmulatorConfig config) throws IOException {
        return Emulator.run(config, null);
    }

    /** Lines the guest printed to standard output. */
    static List<String> stdout(Report report) {
        return report.events().events().stream()
                .filter(event -> event.category().equals("console") && event.action().equals("stdout"))
                .map(event -> (String) event.data().get("text"))
                .toList();
    }

    static List<Event> events(Report report, String category, String action) {
        return report.events().events().stream()
                .filter(event -> event.category().equals(category) && event.action().equals(action))
                .toList();
    }

    /** Runs a harmless fixture's main method on the real JVM and returns what it printed. */
    static List<String> realOutput(Runnable main) {
        PrintStream original = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setOut(new PrintStream(captured, true, StandardCharsets.ISO_8859_1));
        try {
            main.run();
        } finally {
            System.setOut(original);
        }
        return captured.toString(StandardCharsets.ISO_8859_1).lines().toList();
    }

    /**
     * Builds an archive from literal entries, in the given order. Unlike {@link #jar} nothing is
     * added or checked, so malformed and misleading archives can be produced.
     *
     * @param mainClass written to a manifest when not null; null leaves the archive without one
     */
    static Path rawJar(Path file, String mainClass, Map<String, byte[]> entries) throws IOException {
        try (java.util.zip.ZipOutputStream out = new java.util.zip.ZipOutputStream(Files.newOutputStream(file))) {
            if (mainClass != null) {
                out.putNextEntry(new java.util.zip.ZipEntry("META-INF/MANIFEST.MF"));
                out.write(("Manifest-Version: 1.0\r\nMain-Class: " + mainClass + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
            for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
                out.putNextEntry(new java.util.zip.ZipEntry(entry.getKey()));
                out.write(entry.getValue());
                out.closeEntry();
            }
        }
        return file;
    }

    /** The archive entry name of a compiled class. */
    static String entryName(Class<?> cls) {
        return cls.getName().replace('.', '/') + ".class";
    }

    /**
     * Defines a harmless generated class on the real JVM, runs its main method and returns what
     * it printed. Only for classes the tests wrote themselves.
     */
    static List<String> realOutput(String name, byte[] classBytes) {
        ClassLoader loader = new ClassLoader(Fixtures.class.getClassLoader()) {
            @Override
            protected Class<?> findClass(String wanted) throws ClassNotFoundException {
                if (!wanted.equals(name)) {
                    throw new ClassNotFoundException(wanted);
                }
                return defineClass(name, classBytes, 0, classBytes.length);
            }
        };
        return realOutput(() -> {
            try {
                loader.loadClass(name).getMethod("main", String[].class).invoke(null, (Object) new String[0]);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    /**
     * Runs a harmless fixture's main method on the real JVM in a class loader of its own.
     *
     * <p>Fixtures keep static state, so a second run in the same loader would print different
     * values from the first and the comparison with the emulator (which always starts fresh)
     * would depend on test order.
     */
    static List<String> realOutput(Class<?> fixture) {
        java.net.URL classes = fixture.getProtectionDomain().getCodeSource().getLocation();
        return realOutput(() -> {
            try (java.net.URLClassLoader isolated = new java.net.URLClassLoader(new java.net.URL[] {classes},
                    ClassLoader.getPlatformClassLoader())) {
                isolated.loadClass(fixture.getName()).getMethod("main", String[].class).invoke(null, (Object) new String[0]);
            } catch (ReflectiveOperationException | IOException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    /**
     * Runs a harmless fixture's main method in a JVM of its own and returns what it printed.
     * For a fixture that a setting of this JVM would change: the deserialization guard, once
     * a test has started an emulator, applies to every stream in the test JVM.
     */
    static List<String> realOutputInOwnJvm(Class<?> fixture) throws IOException, InterruptedException {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classes = Path.of(fixture.getProtectionDomain().getCodeSource().getLocation().getPath()).toString();
        Process process = new ProcessBuilder(java, "-cp", classes, fixture.getName())
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        process.getOutputStream().close();
        String printed = new String(process.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
        if (process.waitFor() != 0) {
            throw new IllegalStateException(fixture.getName() + " failed on the real JVM: " + printed);
        }
        return printed.lines().toList();
    }

    /**
     * Compiles a test resource holding Java source for a newer Java than the build's, with the
     * compiler of the JDK running the tests.
     *
     * @param release the Java release to compile for, or 0 to compile against the running JDK
     *                itself, which is the only way to name {@code sun.misc} classes
     * @return the class files by archive entry name, in a fixed order
     */
    static Map<String, byte[]> compile(Path directory, String resource, int release) throws IOException {
        Path source = directory.resolve(resource.substring(resource.lastIndexOf('/') + 1));
        try (InputStream in = Fixtures.class.getResourceAsStream(resource)) {
            Files.write(source, in.readAllBytes());
        }
        Path classes = Files.createDirectories(directory.resolve("classes"));
        ByteArrayOutputStream messages = new ByteArrayOutputStream();
        List<String> options = new java.util.ArrayList<>(List.of("-d", classes.toString(), source.toString()));
        if (release > 0) {
            options.addAll(0, List.of("--release", String.valueOf(release)));
        }
        int status = javax.tools.ToolProvider.getSystemJavaCompiler().run(null, messages, messages,
                options.toArray(String[]::new));
        if (status != 0) {
            throw new IllegalStateException("could not compile " + resource + "\n" + messages);
        }
        Map<String, byte[]> entries = new java.util.TreeMap<>();
        try (Stream<Path> files = Files.walk(classes)) {
            for (Path file : (Iterable<Path>) files.filter(Files::isRegularFile)::iterator) {
                entries.put(classes.relativize(file).toString().replace('\\', '/'), Files.readAllBytes(file));
            }
        }
        return entries;
    }

    /** Runs the main method of a harmless class among {@code entries} on the real JVM and returns what it printed. */
    static List<String> realOutput(String name, Map<String, byte[]> entries) {
        ClassLoader loader = new ClassLoader(ClassLoader.getSystemClassLoader()) {
            @Override
            protected Class<?> findClass(String wanted) throws ClassNotFoundException {
                byte[] bytes = entries.get(wanted.replace('.', '/') + ".class");
                if (bytes == null) {
                    throw new ClassNotFoundException(wanted);
                }
                return defineClass(wanted, bytes, 0, bytes.length);
            }
        };
        return realOutput(() -> {
            try {
                loader.loadClass(name).getMethod("main", String[].class).invoke(null, (Object) new String[0]);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    /** The first event of a kind, or a failure that shows what the run did instead. */
    static Event only(Report report, String category, String action) {
        List<Event> found = events(report, category, action);
        if (found.isEmpty()) {
            throw new AssertionError("no " + category + '.' + action + " event\n" + outcomes(report));
        }
        return found.get(0);
    }

    static String outcomes(Report report) {
        StringBuilder text = new StringBuilder();
        report.runs().forEach(run -> text.append(run.entry()).append(" -> ").append(run.outcome())
                .append(run.detail() == null ? "" : ": " + run.detail()).append('\n'));
        report.events().byCategory("gap").forEach(event -> text.append(event.toLine()).append('\n'));
        return text.toString();
    }
}
