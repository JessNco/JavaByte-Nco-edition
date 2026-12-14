package dev.javabyte.env;

import dev.javabyte.fetch.RemoteFetch;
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
 * <p>A loader's URLs are asked of the {@link NetworkSimulator}, which answers from the
 * configuration and sends nothing. A remote {@code jar:} link is the one thing that can be
 * fetched from the real server, and only if {@code network.remoteJars} is {@code on} or the
 * person said yes; see {@link #fetch}.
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
    /**
     * How many downloads from real servers one run may make. A sample decides how many
     * addresses it asks for and how often; without a limit, "on" would let it send requests
     * from this computer to any server it likes for as long as the run lasts.
     */
    public static final int MAX_DOWNLOADS = 16;
    private int downloads;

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
     * <p>Where the archive comes from when it is fetched: the configuration's own answer, if
     * {@code network.http} has a rule for the address (a simulated request, recorded as
     * {@code net.http}); otherwise the real server, through {@link RemoteFetch} (recorded as
     * {@code net.real-download}), at most {@link #MAX_DOWNLOADS} times in one run. With {@code network.mode: offline} nothing is downloaded
     * and the connection fails as every other does.
     *
     * @param archiveUrl the archive's own address, the part of the link before {@code !/}
     * @param origin how the link was used, for the report
     */
    public ClassRepository.Source fetch(String archiveUrl, String origin) throws IOException {
        ClassRepository.Source known = places.get(archiveUrl);
        if (known != null) {
            return known;
        }
        boolean simulated = vm.env.network.isOffline() || vm.env.network.hasHttpRule(archiveUrl);
        // Checked before anybody is asked: a yes could not be acted on.
        String refusal = !simulated && downloads >= MAX_DOWNLOADS && !"off".equals(vm.config.network.remoteJars)
                ? "this run has made " + MAX_DOWNLOADS + " real downloads, the most one run may"
                : refusal(archiveUrl, simulated);
        if (refusal != null) {
            vm.events.addOnce("remote-jar:" + archiveUrl, "net", "remote-jar", "url", archiveUrl, "via", origin,
                    "result", "not fetched: " + refusal);
            throw new ConnectException("Connection refused: connect");
        }
        int status;
        byte[] archive;
        if (simulated) {
            NetworkSimulator.HttpResponse response = vm.env.network.http("GET", archiveUrl, Map.of(), new byte[0]);
            status = response.status();
            archive = response.body();
        } else {
            downloads++;
            RemoteFetch.Result result = RemoteFetch.download(archiveUrl, userAgent());
            status = result.status();
            archive = result.body();
            vm.events.add("net", "real-download", "url", archiveUrl, "via", origin,
                    "requests", String.join(" -> ", result.requests()),
                    "status", status == 0 ? null : status, "size", archive.length,
                    "result", result.error() == null ? "answered by the real server" : result.error());
            if (result.error() != null) {
                vm.events.add("class", "load-archive", "url", archiveUrl, "via", origin, "found", false, "sha256", null);
                if (result.error().startsWith("unknown-host")) {
                    throw new java.net.UnknownHostException(hostOf(archiveUrl));
                }
                throw new ConnectException("Connection refused: connect");
            }
        }
        boolean served = status < 400;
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

    /** What a JVM of the advertised version names itself as, so the request does not name this tool. */
    private String userAgent() {
        return "Java/" + vm.env.properties.getProperty("java.version", "1.8.0_361");
    }

    private static String hostOf(String url) {
        try {
            return new java.net.URI(url).getHost();
        } catch (java.net.URISyntaxException e) {
            return url;
        }
    }

    /**
     * Why the archive is not to be fetched, or null if it is.
     *
     * @param simulated whether the answer would come from the configuration; the question
     *                  says which, since a real download is the bigger thing to allow
     */
    private String refusal(String archiveUrl, boolean simulated) {
        switch (vm.config.network.remoteJars) {
            case "on":
                return null;
            case "ask": {
                Boolean answer = answers.get(archiveUrl);
                if (answer == null) {
                    answer = vm.ask(simulated ? "remote-jar-simulated" : "remote-jar-download", archiveUrl);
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
