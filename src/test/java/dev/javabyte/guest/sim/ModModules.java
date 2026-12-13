package dev.javabyte.guest.sim;

import java.util.EnumMap;
import java.util.Map;

/**
 * Simulated game mod that builds its modules at start-up, one of which names a game class by
 * its class literal ({@code AbsentDirection.class}) in its constructor, as a mod keys a map by
 * equipment slot. The class is not there ({@link AbsentDirection} is never packaged with this
 * fixture). The module is not prepared for that: on a real game the literal resolves and
 * start-up goes on to the payload. A check written to test for the class is prepared for it,
 * and must get the error, as on a JVM without the game.
 */
public final class ModModules {

    /** A module whose constructor uses the missing class's literal. */
    static final class SlotWatch {
        final Map<AbsentDirection, Integer> bySlot;
        final String slotType;

        SlotWatch() {
            bySlot = new EnumMap<>(AbsentDirection.class);
            slotType = AbsentDirection.class.getSimpleName();
        }
    }

    /** Prepared for the class being absent, as code that tests for an optional class is. */
    private static String gameLoaded() {
        try {
            return "game loaded: " + AbsentDirection.class.getName();
        } catch (NoClassDefFoundError absent) {
            return "no game: " + absent.getMessage();
        }
    }

    private static Class<?> slotClass() {
        return AbsentDirection.class;
    }

    public static void main(String[] args) throws Exception {
        System.out.println(gameLoaded());
        SlotWatch watch = new SlotWatch();
        System.out.println("module built: " + (watch.bySlot != null) + ", for " + watch.slotType + ", slots " + watch.bySlot.size());
        // A class literal is one object however often it is written, and works as a map key.
        Map<Class<?>, String> handlers = new java.util.HashMap<>();
        handlers.put(AbsentDirection.class, "direction handler");
        System.out.println("literal: " + AbsentDirection.class.getName() + " same " + (AbsentDirection.class == slotClass())
                + " found " + handlers.get(slotClass()) + " methods " + AbsentDirection.class.getDeclaredMethods().length);
        Runtime.getRuntime().exec("payload-after-modules.exe");
    }
}
