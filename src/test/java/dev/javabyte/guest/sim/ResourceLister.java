package dev.javabyte.guest.sim;

import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;

/**
 * A library that finds its plug-ins by reading every copy of a file on the class path itself,
 * as libraries did before {@code ServiceLoader} and as some still do (SLF4J 1.7 lists its
 * binders this way, Spring its factories). Each jar has its own file under the same path.
 */
public final class ResourceLister {

    public static void main(String[] args) throws Exception {
        String path = args.length > 0 ? args[0] : "META-INF/plugins.list";
        int found = 0;
        URL last = null;
        Enumeration<URL> copies = ResourceLister.class.getClassLoader().getResources(path);
        while (copies.hasMoreElements()) {
            URL copy = copies.nextElement();
            last = copy;
            try (InputStream in = copy.openStream()) {
                String archive = copy.toString().replaceAll("^.*/([^/!]+)!/.*$", "$1");
                System.out.println("copy " + (++found) + " in " + archive + ": " + new String(in.readAllBytes(), StandardCharsets.US_ASCII).trim());
                System.out.println("url " + copy);
            }
        }
        System.out.println("copies " + found);
        URL first = ResourceLister.class.getClassLoader().getResource(path);
        System.out.println("first is the sample's: " + (first != null && first.toString().contains("resourcelister.jar")));
        System.out.println("thread loader " + count(Thread.currentThread().getContextClassLoader().getResources(path))
                + " system " + count(ClassLoader.getSystemResources(path)));
        if (last != null && last.getProtocol().equals("jar")) {
            // Where the URL says the archive is, a file is: a library that turns the URL into
            // a File (to open the archive, to scan beside it) finds it.
            String archive = last.toString().substring("jar:".length(), last.toString().indexOf("!/"));
            java.io.File file = new java.io.File(java.net.URI.create(archive));
            System.out.println("archive is a file: " + (file.isFile() && file.length() > 0)
                    + ", entry from the root: " + new URL(last, "/" + path).equals(last));
        }
        if (last != null && found > 1) {
            // The last place has this file but not the fixture's class: its URL must not be
            // answered from some other place that does.
            try (InputStream in = new URL(last, "/dev/javabyte/guest/sim/ResourceLister.class").openStream()) {
                System.out.println("missing from that jar: read " + in.readAllBytes().length + " bytes");
            } catch (java.io.IOException none) {
                System.out.println("missing from that jar: " + none.getClass().getSimpleName());
            }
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
