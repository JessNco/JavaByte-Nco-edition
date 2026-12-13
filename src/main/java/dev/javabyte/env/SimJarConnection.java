package dev.javabyte.env;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLConnection;
import java.security.cert.Certificate;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.Manifest;

/**
 * Connection for a {@code jar:} URL, serving bytes the emulator already holds.
 *
 * <p>It extends {@link JarURLConnection} because samples cast to it: the usual way to find or
 * open the jar a class came from is {@code ((JarURLConnection) url.openConnection()).getJarFile()}.
 * A real one opens a second connection to the archive's own URL and reads the file or fetches
 * it. This one never does: the constructor only takes the URL apart, the entry's bytes are
 * given to it, and the archive is opened, when asked for, by the code that made the
 * connection, from the virtual disk. The inherited field for the inner connection stays null,
 * and every method of the base class that would use it is overridden.
 */
public final class SimJarConnection extends JarURLConnection {

    /** Opens the archive a {@code jar:} URL names, from the guest's world. */
    @FunctionalInterface
    public interface Archive {
        /** @throws IOException as a JVM that cannot find or read the archive would throw */
        JarFile open() throws IOException;
    }

    private final byte[] data;
    private final Archive archive;
    private final long lastModified;
    private final URL jarFileUrl;
    private JarFile jarFile;

    /**
     * @param url          a {@code jar:} URL
     * @param data         the entry's bytes (none for a directory entry); null when the URL
     *                     names the archive as a whole ({@code jar:...!/})
     * @param archive      opens the archive, when the guest asks for it
     * @param lastModified when the archive was last changed on the virtual disk, in milliseconds; 0 if unknown
     * @throws MalformedURLException if the URL has no {@code !/} or its inner URL cannot be parsed
     */
    public SimJarConnection(URL url, byte[] data, Archive archive, long lastModified) throws MalformedURLException {
        super(url);
        this.data = data;
        this.archive = archive;
        this.lastModified = lastModified;
        // The base class keeps the inner URL on the JDK's own handler, which could open it.
        URL parsed = super.getJarFileURL();
        this.jarFileUrl = new URL(null, parsed.toExternalForm(), new SimURLStreamHandler(parsed.getProtocol(), refused -> {}));
    }

    /** Nothing to open: the bytes are already here. */
    @Override
    public void connect() {
        connected = true;
    }

    /** The archive's URL, on a handler that refuses to open it. */
    @Override
    public URL getJarFileURL() {
        return jarFileUrl;
    }

    /** The entry's name, or null when the URL names the whole archive; parsed from the URL. */
    @Override
    public String getEntryName() {
        return super.getEntryName();
    }

    /** The archive, opened once from the guest's world and then the same object, as a JVM caches it. */
    @Override
    public JarFile getJarFile() throws IOException {
        if (jarFile == null) {
            jarFile = archive.open();
        }
        connected = true;
        return jarFile;
    }

    @Override
    public Manifest getManifest() throws IOException {
        return getJarFile().getManifest();
    }

    @Override
    public JarEntry getJarEntry() throws IOException {
        String name = getEntryName();
        return name == null ? null : getJarFile().getJarEntry(name);
    }

    @Override
    public Attributes getAttributes() throws IOException {
        JarEntry entry = getJarEntry();
        return entry == null ? null : entry.getAttributes();
    }

    @Override
    public Attributes getMainAttributes() throws IOException {
        Manifest manifest = getManifest();
        return manifest == null ? null : manifest.getMainAttributes();
    }

    /** Certificates are known only once the entry has been read to its end; none before, as on a JVM. */
    @Override
    public Certificate[] getCertificates() throws IOException {
        JarEntry entry = getJarEntry();
        return entry == null ? null : entry.getCertificates();
    }

    @Override
    public InputStream getInputStream() throws IOException {
        if (data == null) {
            throw new IOException("no entry name specified");
        }
        connected = true;
        return new ByteArrayInputStream(data);
    }

    @Override
    public int getContentLength() {
        return data == null ? -1 : data.length;
    }

    @Override
    public long getContentLengthLong() {
        return data == null ? -1 : data.length;
    }

    @Override
    public long getLastModified() {
        return lastModified;
    }

    /** By the entry's name, then by its first bytes; a whole archive is {@code x-java/jar}. */
    @Override
    public String getContentType() {
        if (data == null) {
            return "x-java/jar";
        }
        String type = URLConnection.guessContentTypeFromName(getEntryName());
        if (type == null) {
            try {
                type = URLConnection.guessContentTypeFromStream(new ByteArrayInputStream(data));
            } catch (IOException unreadable) {
                type = null;
            }
        }
        return type == null ? "content/unknown" : type;
    }
}
