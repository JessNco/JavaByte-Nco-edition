package dev.javabyte.env;

import java.nio.file.attribute.GroupPrincipal;
import java.nio.file.attribute.UserPrincipal;

/** The owner or group of a file on the virtual disk: a name, and nothing behind it. */
public final class SimPrincipal implements UserPrincipal, GroupPrincipal {

    private final String name;

    public SimPrincipal(String name) {
        this.name = name;
    }

    @Override public String getName() { return name; }
    @Override public String toString() { return name; }
    @Override public int hashCode() { return name.hashCode(); }

    @Override
    public boolean equals(Object other) {
        return other instanceof SimPrincipal principal && principal.name.equals(name);
    }
}
