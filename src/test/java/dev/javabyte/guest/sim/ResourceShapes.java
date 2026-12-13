package dev.javabyte.guest.sim;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;

/**
 * Simulated sample that looks at where it is in the ways a sample does to find, read or copy
 * itself: the connection behind its own class's URL, a directory looked up as a resource, and
 * a loader of its own asked what its jar holds.
 */
public final class ResourceShapes {

    private static final String OWN = "dev/javabyte/guest/sim/ResourceShapes.class";

    public static void main(String[] args) throws Exception {
        ClassLoader loader = ResourceShapes.class.getClassLoader();
        URL own = ResourceShapes.class.getResource("ResourceShapes.class");
        System.out.println("own class: " + own);
        System.out.println("code source: " + ResourceShapes.class.getProtectionDomain().getCodeSource().getLocation());
        if (args.length > 0 && args[0].equals("after-delete")) {
            // A dropper that removes its own jar still has the jar open.
            File self = new File(((JarURLConnection) own.openConnection()).getJarFileURL().toURI());
            System.out.println("deleted itself: " + self.delete() + ", still opens: "
                    + (((JarURLConnection) own.openConnection()).getJarFile().getJarEntry(OWN) != null));
            return;
        }
        URLConnection connection = own.openConnection();
        if (connection instanceof JarURLConnection) {
            throughJar((JarURLConnection) connection);
        } else {
            System.out.println("not in a jar: " + connection.getClass().getName() + ", " + connection.getContentLength() + " bytes"
                    + ", is a file: " + ("file".equals(own.getProtocol()) && new File(own.toURI()).isFile()));
        }

        System.out.println("root: " + loader.getResource(""));
        for (String name : new String[] {"assets", "assets/", "assets/readme.txt", "nowhere/"}) {
            URL found = loader.getResource(name);
            System.out.println("resource " + name + ": " + found);
            if (found != null) {
                try (InputStream in = found.openStream()) {
                    System.out.println("  opens: " + new String(in.readAllBytes(), StandardCharsets.US_ASCII).trim().replace('\n', ','));
                }
            }
        }
        try (InputStream listing = loader.getResourceAsStream("assets/")) {
            System.out.println("directory as a stream: " + (listing != null));
        }

        File plugin = new File(new File(System.getProperty("user.dir")), "plugin.jar");
        if (plugin.isFile()) {
            try (URLClassLoader plugins = new URLClassLoader(new URL[] {plugin.toURI().toURL()})) {
                System.out.println("plugin finds its own: " + plugins.findResource("plugin.txt"));
                System.out.println("plugin finds the sample's class: " + plugins.findResource(OWN));
                System.out.println("plugin gets the sample's class: " + (plugins.getResource(OWN) != null));
                System.out.println("manifests found " + count(plugins.findResources("META-INF/MANIFEST.MF"))
                        + " got " + count(plugins.getResources("META-INF/MANIFEST.MF")));
            }
            System.out.println("application loader finds the plug-in's: "
                    + (loader instanceof URLClassLoader ? String.valueOf(((URLClassLoader) loader).findResource("plugin.txt")) : "not asked"));
        }
    }

    private static void throughJar(JarURLConnection jar) throws IOException {
        System.out.println("entry " + jar.getEntryName() + " of " + jar.getJarFileURL());
        System.out.println("main class " + jar.getMainAttributes().getValue("Main-Class")
                + ", manifest " + (jar.getManifest() != null)
                + ", entry size matches " + (jar.getJarEntry().getSize() == jar.getContentLengthLong())
                + ", in the jar " + (jar.getJarFile().getEntry(jar.getEntryName()) != null)
                + ", same jar " + (jar.getJarFile() == jar.getJarFile()));
        try (InputStream in = jar.getInputStream()) {
            System.out.println("class file magic " + Integer.toHexString(in.read() << 8 | in.read()));
        }
        // The whole archive: how a sample opens the jar it runs from, to copy or unpack itself.
        JarURLConnection whole = (JarURLConnection) new URL("jar:" + jar.getJarFileURL() + "!/").openConnection();
        System.out.println("whole jar: entry " + whole.getEntryName() + ", holds this class "
                + (whole.getJarFile().getJarEntry(OWN) != null) + ", named " + new File(whole.getJarFile().getName()).getName());
        try (InputStream in = whole.getInputStream()) {
            System.out.println("whole jar read: " + in.read());
        } catch (IOException none) {
            System.out.println("whole jar read: " + none.getMessage());
        }
    }

    private static int count(Enumeration<URL> urls) {
        int count = 0;
        while (urls.hasMoreElements()) {
            urls.nextElement();
            count++;
        }
        return count;
    }
}
