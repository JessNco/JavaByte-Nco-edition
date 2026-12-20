package dev.javabyte;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.javabyte.env.SimFile;
import dev.javabyte.env.SimSocket;
import dev.javabyte.env.VirtualFileSystem;
import dev.javabyte.host.HostPolicy;
import dev.javabyte.report.EventLog;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Type;

/**
 * Guards on the properties the emulator's safety depends on. These are structural checks, so
 * they also catch regressions introduced by a newer JDK (for example a new {@code File} method
 * that the simulated file does not yet override).
 */
class SafetyTest {

    /** Public instance methods of {@code base} that {@code sim} inherits instead of overriding. */
    private static List<String> notOverridden(Class<?> base, Class<?> sim) {
        List<String> missing = new ArrayList<>();
        for (Method method : base.getDeclaredMethods()) {
            int modifiers = method.getModifiers();
            if (!Modifier.isPublic(modifiers) || Modifier.isStatic(modifiers) || Modifier.isFinal(modifiers)) {
                continue;
            }
            try {
                sim.getDeclaredMethod(method.getName(), method.getParameterTypes());
            } catch (NoSuchMethodException e) {
                missing.add(method.getName() + Type.getMethodDescriptor(method));
            }
        }
        return missing;
    }

    @Test
    void simulatedFileOverridesEveryFileMethod() {
        assertEquals(List.of(), notOverridden(java.io.File.class, SimFile.class),
                "an inherited File method would act on the real disk");
    }

    /**
     * GAPS 44: the channels and the selector a sample gets are simulations with no provider
     * behind them, so nothing they inherit can reach the operating system.
     */
    @Test
    void simulatedChannelsOverrideEveryChannelMethod() throws Exception {
        assertEquals(List.of(), notOverridden(java.nio.channels.SocketChannel.class, dev.javabyte.env.SimSocketChannel.class),
                "an inherited SocketChannel method could open a real connection");
        assertEquals(List.of(), notOverridden(java.nio.channels.AsynchronousSocketChannel.class,
                dev.javabyte.env.SimAsyncSocketChannel.class), "an inherited channel method could open a real connection");
        dev.javabyte.env.NetworkSimulator network = new dev.javabyte.env.NetworkSimulator(
                new dev.javabyte.config.EmulatorConfig().network, new EventLog(1000, null), new dev.javabyte.report.Artifacts(null));
        try (dev.javabyte.env.SimSocketChannel channel = new dev.javabyte.env.SimSocketChannel(network);
                dev.javabyte.env.SimAsyncSocketChannel async = new dev.javabyte.env.SimAsyncSocketChannel(network);
                dev.javabyte.env.SimSelector selector = new dev.javabyte.env.SimSelector()) {
            assertNull(channel.provider(), "a simulated channel must have no real provider");
            assertNull(async.provider(), "a simulated channel must have no real provider");
            assertNull(selector.provider(), "a simulated selector must have no real provider");
        }
    }

    /** GAPS 44: the simulated selector takes only simulated channels, never a real one. */
    @Test
    void simulatedSelectorRefusesARealChannel() throws Exception {
        Method register = dev.javabyte.env.SimSelector.class.getDeclaredMethod("register",
                java.nio.channels.spi.AbstractSelectableChannel.class, int.class, Object.class);
        register.setAccessible(true);
        java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean();
        // A channel of the test's own, standing for any channel that is not the simulated one.
        java.nio.channels.spi.AbstractSelectableChannel foreign = new java.nio.channels.spi.AbstractSelectableChannel(null) {
            @Override protected void implCloseSelectableChannel() { closed.set(true); }
            @Override protected void implConfigureBlocking(boolean block) { }
            @Override public int validOps() { return java.nio.channels.SelectionKey.OP_READ; }
        };
        try (dev.javabyte.env.SimSelector selector = new dev.javabyte.env.SimSelector()) {
            java.lang.reflect.InvocationTargetException refused = org.junit.jupiter.api.Assertions.assertThrows(
                    java.lang.reflect.InvocationTargetException.class,
                    () -> register.invoke(selector, foreign, java.nio.channels.SelectionKey.OP_READ, null));
            assertTrue(refused.getCause() instanceof java.nio.channels.IllegalSelectorException);
            assertTrue(selector.keys().isEmpty());
        }
    }

    /** GAPS 44: the calls that would make a real channel or selector are never allow-listed. */
    @Test
    void realChannelFactoriesAreNotAllowListed() {
        HostPolicy policy = HostPolicy.defaults();
        for (String owner : List.of("java/nio/channels/SocketChannel", "java/nio/channels/Selector",
                "java/nio/channels/AsynchronousSocketChannel", "java/nio/channels/ServerSocketChannel",
                "java/nio/channels/DatagramChannel", "java/nio/channels/Pipe", "java/nio/channels/spi/SelectorProvider",
                "java/nio/channels/AsynchronousChannelGroup", "java/nio/channels/AsynchronousServerSocketChannel")) {
            assertFalse(policy.allows(owner, "open", null), owner + ".open must stay simulated or blocked");
            assertFalse(policy.allows(owner, "provider", null), owner + ".provider must stay blocked");
        }
    }

    @Test
    void simulatedSocketOverridesEverySocketMethod() {
        assertEquals(List.of(), notOverridden(java.net.Socket.class, SimSocket.class),
                "an inherited Socket method could open a real connection");
    }

    @Test
    void recordingCipherStreamOverridesEveryStreamMethod() {
        assertEquals(List.of(), notOverridden(javax.crypto.CipherInputStream.class, dev.javabyte.env.SimCipherInputStream.class),
                "a read the recording stream does not see would leave decrypted data out of the report");
    }

    @Test
    void simulatedHttpClientOverridesEveryClientMethod() {
        assertEquals(List.of(), notOverridden(java.net.http.HttpClient.class, dev.javabyte.env.SimHttpClient.class),
                "an inherited HttpClient method is JDK code the simulation has no say over");
    }

    @Test
    void simulatedTlsSocketOverridesEverySocketMethod() {
        assertEquals(List.of(), notOverridden(java.net.Socket.class, dev.javabyte.env.SimSslSocket.class),
                "an inherited Socket method could open a real connection");
        assertEquals(List.of(), notOverridden(javax.net.ssl.SSLSocket.class, dev.javabyte.env.SimSslSocket.class));
    }

    /**
     * Like {@link #notOverridden}, but also counting protected methods, which JDK code calls on
     * a handler or provider it has been given.
     */
    private static List<String> notOverriddenIncludingProtected(Class<?> base, Class<?> sim) {
        List<String> missing = new ArrayList<>();
        for (Method method : base.getDeclaredMethods()) {
            int modifiers = method.getModifiers();
            if (!(Modifier.isPublic(modifiers) || Modifier.isProtected(modifiers)) || Modifier.isStatic(modifiers)
                    || Modifier.isFinal(modifiers)) {
                continue;
            }
            try {
                sim.getDeclaredMethod(method.getName(), method.getParameterTypes());
            } catch (NoSuchMethodException e) {
                missing.add(method.getName() + Type.getMethodDescriptor(method));
            }
        }
        return missing;
    }

    @Test
    void simulatedUrlLoaderOverridesEveryLookup() {
        assertEquals(List.of(), notOverridden(java.net.URLClassLoader.class, dev.javabyte.env.SimURLClassLoader.class),
                "an inherited URLClassLoader method could fetch from a real URL");
        assertEquals(List.of(), notOverridden(ClassLoader.class, dev.javabyte.env.SimURLClassLoader.class),
                "an inherited ClassLoader method could look something up for JDK code");
    }

    @Test
    void simulatedLoaderBasesOverrideEveryLookup() throws Exception {
        for (Class<?> sim : List.of(dev.javabyte.env.SimBaseClassLoader.class, dev.javabyte.env.SimSecureClassLoader.class,
                dev.javabyte.env.SimURLClassLoader.class)) {
            assertEquals(List.of(), notOverridden(ClassLoader.class, sim),
                    "an inherited ClassLoader method could look something up for JDK code: " + sim.getSimpleName());
            // The protected methods through which ClassLoader's own code looks things up.
            sim.getDeclaredMethod("loadClass", String.class, boolean.class);
            sim.getDeclaredMethod("findClass", String.class);
            sim.getDeclaredMethod("findResource", String.class);
            sim.getDeclaredMethod("findResources", String.class);
        }
        for (Class<?> sim : List.of(dev.javabyte.env.SimBaseClassLoader.class, dev.javabyte.env.SimSecureClassLoader.class)) {
            sim.getDeclaredMethod("findClass", String.class, String.class);
            sim.getDeclaredMethod("findResource", String.class, String.class);
            sim.getDeclaredMethod("findLibrary", String.class);
            assertNull(((ClassLoader) sim.getConstructor().newInstance()).getParent(),
                    "the real parent of a simulated base is the bootstrap loader: " + sim.getSimpleName());
        }
        assertEquals(List.of(), notOverriddenIncludingProtected(java.security.SecureClassLoader.class,
                dev.javabyte.env.SimSecureClassLoader.class));
    }

    /**
     * A real {@code JarURLConnection} opens a connection of its own to the archive's URL. The
     * simulated one overrides every method that would, and the archive URL it hands out
     * cannot be opened by JDK code.
     */
    @Test
    void simulatedJarConnectionOverridesEveryMethod() throws Exception {
        assertEquals(List.of(), notOverridden(java.net.JarURLConnection.class, dev.javabyte.env.SimJarConnection.class),
                "an inherited JarURLConnection method would open the archive's real URL");
        java.net.URL url = new java.net.URL("jar:file:/nowhere/at/all.jar!/entry.txt");
        dev.javabyte.env.SimJarConnection connection = new dev.javabyte.env.SimJarConnection(url, new byte[] {1}, () -> {
            throw new java.io.FileNotFoundException("not asked for in this test");
        }, 0);
        assertEquals("file:/nowhere/at/all.jar", connection.getJarFileURL().toExternalForm());
        org.junit.jupiter.api.Assertions.assertThrows(java.net.ConnectException.class,
                () -> connection.getJarFileURL().openConnection(), "the archive's URL must not be openable by JDK code");
        connection.connect();
        assertEquals(1, connection.getContentLength());
        assertEquals("entry.txt", connection.getEntryName());
    }

    @Test
    void simulatedProviderOverridesEveryMethod() {
        assertEquals(List.of(), notOverriddenIncludingProtected(java.security.Provider.class, dev.javabyte.env.SimProvider.class),
                "an inherited Provider method could let a guest change reach the JDK's services");
    }

    @Test
    void simulatedUrlHandlerOverridesEveryMethod() {
        assertEquals(List.of(), notOverriddenIncludingProtected(java.net.URLStreamHandler.class,
                dev.javabyte.env.SimURLStreamHandler.class), "an inherited handler method could resolve a host name");
    }

    @Test
    void simulatedUrlHandlerNeverResolves() throws Exception {
        dev.javabyte.env.SimURLStreamHandler handler = new dev.javabyte.env.SimURLStreamHandler("http", url -> { });
        URL first = new URL(null, "http://javabyte-safety.invalid/a", handler);
        URL second = new URL(null, "http://JAVABYTE-SAFETY.invalid:80/a", handler);
        assertTrue(first.equals(second), "same host, compared as text, and the default port");
        assertTrue(first.sameFile(second));
        assertEquals(first.hashCode(), second.hashCode());
        assertEquals(new URL(null, "http://javabyte-safety.invalid/a", handler).hashCode(), first.hashCode(),
                "the hash depends on the text alone, so every run sees the same one");
    }

    @Test
    void defaultPolicyKeepsDangerousMembersOut() {
        HostPolicy policy = HostPolicy.defaults();
        assertTrue(policy.allows("java/lang/String", "length", "()I"));
        assertTrue(policy.allows("java/util/ArrayList", "<init>", "()V"));
        assertTrue(policy.allows("java/lang/Thread", "getName", "()Ljava/lang/String;"));
        assertTrue(policy.allows("java/io/PrintStream", "<init>", "(Ljava/io/OutputStream;)V"));

        assertFalse(policy.allows("java/lang/Runtime", "exec", "(Ljava/lang/String;)Ljava/lang/Process;"));
        assertFalse(policy.allows("java/lang/System", "exit", "(I)V"));
        assertFalse(policy.allows("java/lang/Thread", "start", "()V"));
        assertFalse(policy.allows("java/lang/ProcessBuilder", "start", "()Ljava/lang/Process;"));
        assertFalse(policy.allows("java/lang/ClassLoader", "defineClass", "(Ljava/lang/String;[BII)Ljava/lang/Class;"));
        assertFalse(policy.allows("java/io/FileOutputStream", "<init>", "(Ljava/lang/String;)V"));
        assertFalse(policy.allows("java/io/PrintStream", "<init>", "(Ljava/lang/String;)V"));
        assertFalse(policy.allows("java/net/Socket", "<init>", "(Ljava/lang/String;I)V"));
        assertFalse(policy.allows("java/net/URL", "openConnection", "()Ljava/net/URLConnection;"));
        assertFalse(policy.allows("java/net/URL", "sameFile", "(Ljava/net/URL;)Z"), "resolves both hosts");
        assertFalse(policy.allows("java/net/InetAddress", "getCanonicalHostName", "()Ljava/lang/String;"), "a reverse lookup");
        assertFalse(policy.allows("java/security/Provider", "put", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"));
        assertFalse(policy.allows("java/security/Provider", "<init>", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V"),
                "a guest subclass of Provider would be a real provider");
        assertTrue(policy.allows("java/security/Provider", "getName", "()Ljava/lang/String;"));
        assertFalse(policy.allows("java/util/ResourceBundle$Control", "newBundle", null), "asks a loader for a class");
        assertFalse(policy.allows("java/security/SecureClassLoader", "defineClass", null),
                "only constructors are listed, for the simulated base of a sample's own loader");
        assertFalse(policy.allows("java/util/Timer", "<init>", "()V"));
        assertFalse(policy.allows("java/nio/file/Files", "write", null));
        assertFalse(policy.allows("java/lang/reflect/Method", "invoke", null));
        assertFalse(policy.allows("sun/misc/Unsafe", "allocateMemory", "(J)J"));
        assertFalse(policy.allows("dev/javabyte/vm/VirtualMachine", "cancel", "()V"), "emulator internals are off-limits");
    }

    @Test
    void userPolicyRulesAreApplied() {
        HostPolicy policy = HostPolicy.defaults();
        policy.deny("java/util/Random");
        policy.allow("java/awt/Point");
        assertFalse(policy.allows("java/util/Random", "nextInt", "()I"));
        assertTrue(policy.allows("java/awt/Point", "<init>", "()V"));
    }

    @Test
    void virtualFileSystemUsesWindowsPathRules() {
        VirtualFileSystem fs = new VirtualFileSystem(true, new EventLog(100, null), 1 << 20, 0);
        fs.setWorkingDirectory("C:\\Users\\admin\\Downloads");
        assertEquals("C:\\Users\\admin\\Downloads\\a.txt", fs.absolute("a.txt"));
        assertEquals("C:\\Users\\admin\\b.txt", fs.absolute("..\\b.txt"));
        assertEquals("C:\\Temp\\x", fs.absolute("C:/Temp//x/"));
        assertEquals("C:\\Temp\\x", fs.absolute("/C:/Temp/x"), "URL-style path with a leading slash");
        assertEquals("x.bin", fs.name("C:\\Temp\\x.bin"));
        assertEquals("C:\\Temp", fs.parent("C:\\Temp\\x.bin"));
        assertEquals("C:\\", fs.parent("C:\\Temp"));
        assertNull(fs.parent("C:\\"));
        assertNull(fs.parent("relative.txt"));

        fs.write("C:\\Temp\\Dir\\File.TXT", new byte[] {1, 2, 3});
        assertTrue(fs.isFile("c:\\temp\\dir\\file.txt"), "Windows names are case-insensitive");
        assertTrue(fs.isDirectory("C:\\Temp\\Dir"), "parents are created implicitly");
        assertEquals(List.of("File.TXT"), fs.list("C:\\Temp\\Dir"));
        assertTrue(fs.delete("C:\\Temp\\Dir\\File.TXT"));
        assertNull(fs.read("C:\\Temp\\Dir\\File.TXT"));
    }

    @Test
    void virtualFileSystemUsesUnixPathRules() {
        VirtualFileSystem fs = new VirtualFileSystem(false, new EventLog(100, null), 1 << 20, 0);
        fs.setWorkingDirectory("/home/user");
        assertEquals("/home/user/a", fs.absolute("a"));
        assertEquals("/etc/passwd", fs.absolute("/etc/./x/../passwd"));
        fs.write("/tmp/A", new byte[0]);
        assertFalse(fs.isFile("/tmp/a"), "Unix names are case-sensitive");
    }
}
