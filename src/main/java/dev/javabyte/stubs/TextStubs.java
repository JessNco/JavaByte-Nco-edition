package dev.javabyte.stubs;

import dev.javabyte.host.CallContext;
import dev.javabyte.host.Stub;
import dev.javabyte.host.StubRegistry;
import dev.javabyte.vm.VirtualMachine;
import java.io.ByteArrayOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * The guest's default charset and line ending.
 *
 * <p>A JVM fixes both at start-up, and the JDK code that runs for real uses the analysis JVM's:
 * UTF-8 and, on Linux, a bare line feed. The guest is told otherwise ({@code file.encoding} is
 * Cp1252 and {@code line.separator} is CR LF for Java 8 on Windows), and programs written for
 * that depend on it without saying so: a string obfuscator that keeps cipher bytes in a
 * {@code new String(bytes)}, a batch file written with {@code println}.
 *
 * <p>Neither default can be changed for one run, so each JDK entry point that takes the default
 * is answered with its sibling that takes the value: {@code new String(bytes)} becomes
 * {@code new String(bytes, charset)}, {@code println(x)} becomes {@code print(x)} followed by
 * the guest's line ending. What JDK code does on its own account, out of the guest's sight, is
 * not reached; the entry points here are the ones a program can name.
 */
public final class TextStubs {

    private TextStubs() {}

    private static final String CHARSET = "Ljava/nio/charset/Charset;";

    /**
     * Constructors that take the default charset, each with the descriptor of the sibling that
     * names one. The sibling's parameters are the original's, then any listed here, then the
     * charset.
     */
    private record Explicit(String desc, Object[] between) {}

    private static final Map<String, Explicit> CONSTRUCTORS = Map.ofEntries(
            Map.entry("java/lang/String.<init>([B)V", new Explicit("([B" + CHARSET + ")V", new Object[0])),
            Map.entry("java/lang/String.<init>([BII)V", new Explicit("([BII" + CHARSET + ")V", new Object[0])),
            Map.entry("java/io/InputStreamReader.<init>(Ljava/io/InputStream;)V",
                    new Explicit("(Ljava/io/InputStream;" + CHARSET + ")V", new Object[0])),
            Map.entry("java/io/OutputStreamWriter.<init>(Ljava/io/OutputStream;)V",
                    new Explicit("(Ljava/io/OutputStream;" + CHARSET + ")V", new Object[0])),
            // The print classes have no (stream, charset) form; false is "do not flush each line",
            // which is what the one-argument form means.
            Map.entry("java/io/PrintStream.<init>(Ljava/io/OutputStream;)V",
                    new Explicit("(Ljava/io/OutputStream;Z" + CHARSET + ")V", new Object[] {0})),
            Map.entry("java/io/PrintStream.<init>(Ljava/io/OutputStream;Z)V",
                    new Explicit("(Ljava/io/OutputStream;Z" + CHARSET + ")V", new Object[0])),
            Map.entry("java/io/PrintWriter.<init>(Ljava/io/OutputStream;)V",
                    new Explicit("(Ljava/io/OutputStream;Z" + CHARSET + ")V", new Object[] {0})),
            Map.entry("java/io/PrintWriter.<init>(Ljava/io/OutputStream;Z)V",
                    new Explicit("(Ljava/io/OutputStream;Z" + CHARSET + ")V", new Object[0])),
            Map.entry("java/util/Scanner.<init>(Ljava/io/InputStream;)V",
                    new Explicit("(Ljava/io/InputStream;" + CHARSET + ")V", new Object[0])),
            Map.entry("java/util/Scanner.<init>(Ljava/nio/channels/ReadableByteChannel;)V",
                    new Explicit("(Ljava/nio/channels/ReadableByteChannel;" + CHARSET + ")V", new Object[0])));

    /**
     * A constructor call with the guest's default charset made explicit.
     *
     * @param desc the descriptor to call instead
     * @param args the arguments for it
     */
    public record Call(String desc, Object[] args) {}

    /**
     * The call to make in place of a JDK constructor that would take the analysis JVM's default
     * charset, or null if the constructor is not one of those. The router asks this for the
     * {@code super(...)} call of a sample's own subclass, which no stub can answer because the
     * object must be the sample's.
     */
    public static Call withCharset(VirtualMachine vm, String owner, String desc, Object[] args) {
        Explicit explicit = CONSTRUCTORS.get(owner + ".<init>" + desc);
        if (explicit == null) {
            return null;
        }
        Object[] all = java.util.Arrays.copyOf(args, args.length + explicit.between().length + 1);
        System.arraycopy(explicit.between(), 0, all, args.length, explicit.between().length);
        all[all.length - 1] = vm.env.defaultCharset();
        return new Call(explicit.desc(), all);
    }

    /** Installs the stubs. Must run after the groups whose stubs it wraps ({@code TimeStubs}, {@code FileStubs}). */
    static void install(VirtualMachine vm) {
        installCharset(vm);
        // With the same line ending on both sides the JDK's own code is already right.
        if (!vm.env.lineSeparator().equals(System.lineSeparator())) {
            installLineEndings(vm, vm.env.lineSeparator());
        }
    }

    // ------------------------------------------------------------------ charset

    private static void installCharset(VirtualMachine vm) {
        StubRegistry stubs = vm.stubs;
        Charset charset = vm.env.defaultCharset();

        for (String key : CONSTRUCTORS.keySet()) {
            String owner = key.substring(0, key.indexOf('.'));
            String desc = key.substring(key.indexOf('('));
            stubs.on(owner, "<init>", desc, ctx -> {
                Call call = withCharset(vm, owner, desc, ctx.args);
                return ctx.proceedAs("<init>", call.desc(), call.args());
            });
        }
        stubs.on("java/lang/String", "getBytes", "()[B", ctx -> ((String) ctx.receiver).getBytes(charset));
        stubs.on("java/nio/charset/Charset", "defaultCharset", ctx -> charset);
        stubs.on("java/io/ByteArrayOutputStream", "toString", "()Ljava/lang/String;", ctx ->
                ctx.receiver instanceof ByteArrayOutputStream
                        ? ctx.proceedAs("toString", "(" + CHARSET + ")Ljava/lang/String;", new Object[] {charset})
                        : ctx.proceed());
        stubs.on("java/net/URLEncoder", "encode", "(Ljava/lang/String;)Ljava/lang/String;", ctx ->
                ctx.proceedAs("encode", "(Ljava/lang/String;" + CHARSET + ")Ljava/lang/String;", new Object[] {ctx.arg(0), charset}));
        stubs.on("java/net/URLDecoder", "decode", "(Ljava/lang/String;)Ljava/lang/String;", ctx ->
                ctx.proceedAs("decode", "(Ljava/lang/String;" + CHARSET + ")Ljava/lang/String;", new Object[] {ctx.arg(0), charset}));
        // A Formatter over a stream encodes what it formats; the locale is the guest's, as for
        // the other Formatter constructors (TimeStubs).
        stubs.on("java/util/Formatter", "<init>", "(Ljava/io/OutputStream;)V", ctx ->
                ctx.proceedAs("<init>", "(Ljava/io/OutputStream;Ljava/lang/String;Ljava/util/Locale;)V",
                        new Object[] {ctx.arg(0), charset.name(), vm.env.region.locale}));
    }

    // ------------------------------------------------------------------ line endings

    /** The parameter lists of {@code println}, on {@code PrintStream} and {@code PrintWriter} alike. */
    private static final List<String> PRINTED = List.of("Z", "C", "I", "J", "F", "D", "[C", "Ljava/lang/String;", "Ljava/lang/Object;");

    private static void installLineEndings(VirtualMachine vm, String ending) {
        StubRegistry stubs = vm.stubs;

        // PrintStream.println(x) is print(x) and then the line ending, written by a private
        // method. print(x) is called as the sample's code would call it, so an override in the
        // sample's subclass runs; the ending is written by the JDK's own print(String), which
        // an override does not see, as it does not see the private method.
        String stream = "java/io/PrintStream";
        Stub endStreamLine = ctx -> ctx.receiver instanceof java.io.PrintStream
                ? vm.host.invoke(stream, "print", "(Ljava/lang/String;)V", ctx.receiver, new Object[] {ending}, true)
                : ctx.proceed();
        stubs.on(stream, "println", "()V", endStreamLine);
        for (String printed : PRINTED) {
            stubs.on(stream, "println", "(" + printed + ")V", ctx -> {
                if (!(ctx.receiver instanceof java.io.PrintStream)) {
                    return ctx.proceed();
                }
                printValue(vm, stream, printed, ctx);
                return endStreamLine.call(ctx);
            });
        }

        // PrintWriter.println(x) is print(x) and then println(), both overridable. println()
        // writes the ending straight to the writer underneath and flushes it if the PrintWriter
        // was made to flush each line. Neither the writer underneath nor that setting can be
        // read, so two of the JDK's own methods are run, past any override: write(String, int,
        // int), which only passes the text down, and format with nothing to format, which only
        // does the flush.
        String writer = "java/io/PrintWriter";
        stubs.on(writer, "println", "()V", ctx -> {
            if (!(ctx.receiver instanceof PrintWriter)) {
                return ctx.proceed();
            }
            vm.host.invoke(writer, "write", "(Ljava/lang/String;II)V", ctx.receiver, new Object[] {ending, 0, ending.length()}, true);
            vm.host.invoke(writer, "format", "(Ljava/lang/String;[Ljava/lang/Object;)L" + writer + ";", ctx.receiver,
                    new Object[] {"", new Object[0]}, true);
            return null;
        });
        for (String printed : PRINTED) {
            stubs.on(writer, "println", "(" + printed + ")V", ctx -> {
                if (!(ctx.receiver instanceof PrintWriter)) {
                    return ctx.proceed();
                }
                printValue(vm, writer, printed, ctx);
                vm.router.invokeVirtual(writer, "println", "()V", ctx.receiver, new Object[0]);
                return null;
            });
        }

        // BufferedWriter.newLine() is write(lineSeparator), overridable.
        stubs.on("java/io/BufferedWriter", "newLine", "()V", ctx -> ctx.receiver instanceof java.io.BufferedWriter
                ? vm.router.invokeVirtual("java/io/BufferedWriter", "write", "(Ljava/lang/String;)V", ctx.receiver, new Object[] {ending})
                : ctx.proceed());

        // %n in a format string. The Formatter writes the analysis JVM's line ending for it, so
        // the guest's is put into the format string in its place.
        String objects = "[Ljava/lang/Object;";
        String locale = "Ljava/util/Locale;";
        String string = "Ljava/lang/String;";
        formatArgument(vm, "java/lang/String", "format", "(" + string + objects + ")" + string, 0, ending);
        formatArgument(vm, "java/lang/String", "format", "(" + locale + string + objects + ")" + string, 1, ending);
        formatArgument(vm, "java/lang/String", "formatted", "(" + objects + ")" + string, -1, ending);
        for (String owner : List.of(stream, writer, "java/util/Formatter")) {
            for (String name : owner.equals("java/util/Formatter") ? List.of("format") : List.of("format", "printf")) {
                formatArgument(vm, owner, name, "(" + string + objects + ")L" + owner + ";", 0, ending);
                formatArgument(vm, owner, name, "(" + locale + string + objects + ")L" + owner + ";", 1, ending);
            }
        }

        // The JDK writes these line by line with its own line ending. They are made in memory
        // and handed to the sample's stream or writer with the guest's.
        stubs.on("java/util/Properties", "store", ctx -> storeProperties(vm, ctx, ending));
        for (String target : List.of("Ljava/io/PrintStream;", "Ljava/io/PrintWriter;")) {
            stubs.on("java/lang/Throwable", "printStackTrace", "(" + target + ")V", ctx -> {
                if (!(ctx.receiver instanceof Throwable) || ctx.arg(0) == null) {
                    return ctx.proceed();
                }
                StringWriter text = new StringWriter();
                PrintWriter lines = new PrintWriter(text);
                vm.host.invoke("java/lang/Throwable", "printStackTrace", "(Ljava/io/PrintWriter;)V", ctx.receiver,
                        new Object[] {lines}, ctx.special);
                lines.flush();
                String owner = target.substring(1, target.length() - 1);
                return vm.router.invokeVirtual(owner, "print", "(Ljava/lang/String;)V", ctx.arg(0),
                        new Object[] {withEnding(text.toString(), ending)});
            });
        }
    }

    /**
     * The {@code print(x)} half of {@code println(x)}, called as the sample's code would call
     * it. For an object the JDK takes its text first and prints that, so the text is taken the
     * way the guest's {@code String.valueOf} takes it and goes to {@code print(String)}.
     */
    private static void printValue(VirtualMachine vm, String owner, String printed, CallContext ctx) {
        if (printed.equals("Ljava/lang/Object;")) {
            Object text = vm.router.invokeStatic("java/lang/String", "valueOf", "(Ljava/lang/Object;)Ljava/lang/String;", ctx.args);
            vm.router.invokeVirtual(owner, "print", "(Ljava/lang/String;)V", ctx.receiver, new Object[] {text});
        } else {
            vm.router.invokeVirtual(owner, "print", "(" + printed + ")V", ctx.receiver, ctx.args);
        }
    }

    /**
     * Wraps the answer to a formatting method so that {@code %n} in its format string gives the
     * guest's line ending. Whatever answered before (the JDK, or the stub that supplies the
     * guest's locale) still does the formatting.
     *
     * <p>The Formatter writes the analysis JVM's line ending for {@code %n}. The guest's is
     * passed as one more argument, after the program's own, and each {@code %n} becomes a
     * reference to it by position, which leaves the numbering of the other arguments alone and
     * keeps the ending a piece of output of its own, as {@code %n} is.
     *
     * @param formatIndex the argument that is the format string, or -1 if the receiver is; the
     *                    argument after it is the array of values
     */
    private static void formatArgument(VirtualMachine vm, String owner, String name, String desc, int formatIndex, String ending) {
        Stub before = vm.stubs.find(owner, name, desc, vm.host::findClass);
        vm.stubs.on(owner, name, desc, ctx -> {
            Object format = formatIndex < 0 ? ctx.receiver : ctx.arg(formatIndex);
            CallContext changed = ctx;
            if (format instanceof String text && text.contains("%n")) {
                Object[] values = ctx.arg(formatIndex + 1) instanceof Object[] given ? given : new Object[0];
                String rewritten = lineEndingsIn(text, values.length + 1);
                Object[] args = ctx.args.clone();
                args[formatIndex + 1] = java.util.Arrays.copyOf(values, values.length + 1, Object[].class);
                ((Object[]) args[formatIndex + 1])[values.length] = ending;
                if (formatIndex >= 0) {
                    args[formatIndex] = rewritten;
                }
                changed = new CallContext(vm, ctx.owner, ctx.name, ctx.desc, formatIndex < 0 ? rewritten : ctx.receiver, args, ctx.special);
            }
            return before != null ? before.call(changed) : changed.proceed();
        });
    }

    /**
     * A format string with each {@code %n} replaced by a reference to the argument at that
     * position (counted from 1). {@code %%} is a literal percent sign, so an n after one is
     * left alone.
     */
    static String lineEndingsIn(String format, int position) {
        StringBuilder changed = new StringBuilder(format.length() + 8);
        for (int i = 0; i < format.length(); i++) {
            char c = format.charAt(i);
            if (c == '%' && i + 1 < format.length()) {
                char next = format.charAt(i + 1);
                if (next == 'n') {
                    changed.append('%').append(position).append("$s");
                    i++;
                    continue;
                }
                if (next == '%') {
                    changed.append("%%");
                    i++;
                    continue;
                }
            }
            changed.append(c);
        }
        return changed.toString();
    }

    /** Text the JDK wrote with the analysis JVM's line ending, with the guest's instead. */
    private static String withEnding(String text, String ending) {
        return text.replace(System.lineSeparator(), ending);
    }

    /**
     * {@code Properties.store}: the real method writes into memory, and the text goes to the
     * sample's stream (as ISO 8859-1, which is what store writes) or writer, then a flush, as
     * the real one ends.
     */
    private static Object storeProperties(VirtualMachine vm, CallContext ctx, String ending) throws Exception {
        if (!(ctx.receiver instanceof Properties) || ctx.argCount() != 2 || ctx.arg(0) == null) {
            return ctx.proceed();
        }
        boolean toStream = ctx.desc.startsWith("(Ljava/io/OutputStream;");
        Object memory = toStream ? new ByteArrayOutputStream() : new StringWriter();
        ctx.proceedWith(new Object[] {memory, ctx.arg(1)});
        if (toStream) {
            byte[] bytes = withEnding(((ByteArrayOutputStream) memory).toString(StandardCharsets.ISO_8859_1), ending)
                    .getBytes(StandardCharsets.ISO_8859_1);
            vm.router.invokeVirtual("java/io/OutputStream", "write", "([B)V", ctx.arg(0), new Object[] {bytes});
            vm.router.invokeVirtual("java/io/OutputStream", "flush", "()V", ctx.arg(0), new Object[0]);
        } else {
            vm.router.invokeVirtual("java/io/Writer", "write", "(Ljava/lang/String;)V", ctx.arg(0),
                    new Object[] {withEnding(memory.toString(), ending)});
            vm.router.invokeVirtual("java/io/Writer", "flush", "()V", ctx.arg(0), new Object[0]);
        }
        return null;
    }
}
