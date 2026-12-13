package dev.javabyte.env;

import dev.javabyte.model.ClassRepository;
import dev.javabyte.vm.VirtualMachine;
import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.ConnectException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;

/**
 * The archives a run has read from addresses the sample gave: the URLs of a {@code
 * URLClassLoader} and {@code jar:} links to an archive on the web. Each distinct archive is
 * unpacked once and becomes one place classes and resources come from.
 *
 * <p>Nothing here reaches a real network. A web address is asked of the {@link
 * NetworkSimulator}, which answers from the configuration and records the request.
 *
 * <p>Fetching and mounting happen on the emulator thread only. {@link #at} may be read from
 * any thread, since {@link SimLoaderSupport} answers JDK code wherever it runs.
 */
public final class RemoteArchives {

    private final VirtualMachine vm;
    /**
     * Which place an address's archive is, keyed by the address; and each archive's place keyed
     * by {@code sha256:<digest>}. An address that was tried and had no archive maps to null.
     */
    private final Map<String, ClassRepository.Source> places = Collections.synchronizedMap(new HashMap<>());
    /** What the person answered when asked about an address, so that each is asked once. */
    private final Map<String, Boolean> answers = new HashMap<>();

    public RemoteArchives(VirtualMachine vm) {
        this.vm = vm;
    }

    /** True for an archive address on the web, the kind {@code network.remoteJars} decides about. */
    public static boolean isRemote(String archiveUrl) {
        return archiveUrl.regionMatches(true, 0, "http://", 0, 7) || archiveUrl.regionMatches(true, 0, "https://", 0, 8);
    }

    /** True if the address has been read already, whether or not an archive was there. */
    public boolean tried(String url) {
        return places.containsKey(url);
    }

    /** The place the archive at an address was unpacked to; null if none was. */
    public ClassRepository.Source at(String url) {
        return places.get(url);
    }

    /** Notes that another spelling of an address names an archive already unpacked. */
    public void mount(String url, ClassRepository.Source place) {
        places.put(url, place);
    }

    /** Notes that an address was read and had no archive, so that a loader does not read it again. */
    public void none(String url) {
        places.put(url, null);
    }

    /**
     * Unpacks an archive read from an address and saves a copy under {@code loaded-archives/}.
     *
     * <p>The same bytes under another address are the same archive: unpacking them again would
     * keep a second copy of every entry, as often as the sample cares to ask.
     *
     * @param origin how the archive was asked for, for the report
     * @return the place the archive's files are at
     */
    public ClassRepository.Source mount(String url, byte[] archive, String origin) throws IOException {

        String digest = VirtualMachine.sha256(archive);
        ClassRepository.Source place = places.get("sha256:" + digest);
        if (place == null) {
            place = new ClassRepository.Source(ClassRepository.SourceKind.URL, url);
            places.put("sha256:" + digest, place);
            vm.classes.addArchive(archive, origin + ":" + url, place);
            vm.artifacts.save("loaded-archives", digest.substring(0, 16) + ".jar", archive);
        }
        places.put(url, place);
        return place;
    }

    /**
     * The archive behind a {@code jar:} link to a web address, fetched if {@code
     * network.remoteJars} allows it. Fails as the link would on a JVM: a connection that is
     * refused, an address with nothing at it, an answer that is no archive.
     *
     * <p>When the option is {@code off}, or {@code ask} and the answer is no or nobody can be
     * asked, no request is made: the attempt is recorded once as {@code net.remote-jar} and the
     * connection is refused.
     *
     * @param archiveUrl the archive's own address, the part of the link before {@code !/}
     * @param origin how the link was used, for the report
     */
    public ClassRepository.Source fetch(String archiveUrl, String origin) throws IOException {
        ClassRepository.Source known = places.get(archiveUrl);
        if (known != null) {
            return known;
        }
        String refusal = refusal(archiveUrl);
        if (refusal != null) {
            vm.events.addOnce("remote-jar:" + archiveUrl, "net", "remote-jar", "url", archiveUrl, "via", origin,
                    "result", "not fetched: " + refusal);
            throw new ConnectException("Connection refused: connect");
        }
        NetworkSimulator.HttpResponse response = vm.env.network.http("GET", archiveUrl, Map.of(), new byte[0]);
        byte[] archive = response.body();
        boolean served = response.status() < 400;
        boolean readable = served && isArchive(archive);
        vm.events.add("class", "load-archive", "url", archiveUrl, "via", origin, "found", readable,
                "sha256", readable ? VirtualMachine.sha256(archive) : null);
        if (!served) {
            throw new FileNotFoundException(archiveUrl);
        }
        if (!readable) {
            throw new ZipException(archive.length == 0 ? "zip file is empty" : "error in opening zip file");
        }
        return mount(archiveUrl, archive, origin);
    }

    /** Why the archive is not to be fetched, or null if it is. */
    private String refusal(String archiveUrl) {
        switch (vm.config.network.remoteJars) {
            case "on":
                return null;
            case "ask": {
                Boolean answer = answers.get(archiveUrl);
                if (answer == null) {
                    answer = vm.ask("remote-jar", archiveUrl);
                    if (answer == null) {
                        // Not remembered: the next attempt may find somebody to ask.
                        return "network.remoteJars is ask and nobody could be asked";
                    }
                    answers.put(archiveUrl, answer);
                }
                return answer ? null : "refused when asked (network.remoteJars is ask)";
            }
            default:
                return "network.remoteJars is off";
        }
    }

    /** True if the bytes read as a zip with at least one entry. */
    private static boolean isArchive(byte[] data) {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(data))) {
            return zip.getNextEntry() != null;
        } catch (IOException notAnArchive) {
            return false;
        }
    }
}
