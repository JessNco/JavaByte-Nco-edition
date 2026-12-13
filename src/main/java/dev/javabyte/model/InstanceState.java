package dev.javabyte.model;

/**
 * Guest-visible state of one instance: its interpreted class and its field values.
 *
 * <p>Fields live in a flat array indexed by slots assigned in {@link GuestClass}. An array is used
 * instead of a map because field access is one of the hottest interpreter operations.
 */
public final class InstanceState {

    public final GuestClass type;
    public final Object[] fields;

    /**
     * Values written to fields that have no slot: those the class would inherit from a
     * superclass that is nowhere, by name and descriptor. Null until the first such write;
     * nearly every object has none.
     */
    private java.util.Map<String, Object> unplaced;

    public InstanceState(GuestClass type) {
        this.type = type;
        this.fields = type.newFieldArray();
    }

    /** Copy constructor used by {@code Object.clone()}; field values are copied shallowly, as the JVM does. */
    public InstanceState(InstanceState other) {
        this.type = other.type;
        this.fields = other.fields.clone();
        this.unplaced = other.unplaced == null ? null : new java.util.HashMap<>(other.unplaced);
    }

    /**
     * Keeps a value written to a field the class has no slot for.
     *
     * @param field the field's name and descriptor
     */
    public void putUnplaced(String field, Object value) {
        if (unplaced == null) {
            unplaced = new java.util.HashMap<>();
        }
        unplaced.put(field, value);
    }

    /**
     * The value last written to a field the class has no slot for.
     *
     * @param field  the field's name and descriptor
     * @param unset  what to answer if nothing was written
     */
    public Object unplaced(String field, Object unset) {
        return unplaced == null || !unplaced.containsKey(field) ? unset : unplaced.get(field);
    }
}
