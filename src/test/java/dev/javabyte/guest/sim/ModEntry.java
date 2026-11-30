package dev.javabyte.guest.sim;

/**
 * Shaped like a Forge mod class: no main method, and its work starts in a constructor that
 * the framework calls with objects of its own.
 */
public final class ModEntry {

    public ModEntry(ModBus bus, String name) {
        System.out.println("constructed for " + name);
        bus.register(this);
        System.out.println("registered");
    }
}
