package dev.javabyte.guest.sim;

/**
 * Stands for a class of a modding framework. {@link ModEntry} is compiled against it, but it
 * is left out of the sample jar, as the framework is left out of a real mod.
 */
public interface ModBus {
    void register(Object listener);
}
