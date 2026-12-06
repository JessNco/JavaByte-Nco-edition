package dev.javabyte.guest.sim;

/**
 * A logging back end that ships in its own jar, with its own service file, as a real back end
 * does. Put on the class path next to {@link LoggerLookup}, it must be found too.
 */
public final class ExtraBackend implements LoggerLookup.Backend {
    @Override
    public String name() {
        return "extra";
    }
}
