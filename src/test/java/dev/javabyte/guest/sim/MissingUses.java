package dev.javabyte.guest.sim;

/**
 * Simulated sample that uses classes of a library the analysis lacks ({@link AbsentTypes},
 * never packaged with it) in the ways that involve no call on the class: a type test, a cast,
 * a new array, a field inherited from it, a lookup of an enum constant by name, and an
 * instance made from its class object. On the machine it was written for, each of these
 * works and it goes on to its payload.
 */
public final class MissingUses {

    /** Inherits its fields from a class that is not there. */
    static final class Module extends AbsentTypes.Base {
        Module() {
            charge = 7;
            label = "armed";
            history = new long[] {3L, 4L};
        }

        String state() {
            charge += 1;
            return label + ':' + charge + ':' + history.length;
        }
    }

    /** Prepared for the class being absent, as code that tests for an optional library is. */
    private static String probe(Object value) {
        try {
            return "probed: " + (value instanceof AbsentTypes.Probed);
        } catch (NoClassDefFoundError absent) {
            return "no library: " + absent.getMessage();
        }
    }

    private static String cast(Object value) {
        try {
            AbsentTypes.Cast cast = (AbsentTypes.Cast) value;
            return "cast passed: " + (cast != null);
        } catch (ClassCastException refused) {
            return "cast refused";
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void main(String[] args) throws Exception {
        Object text = "text";
        System.out.println(probe(text));
        System.out.println(probe(null));
        System.out.println("checked: " + (text instanceof AbsentTypes.Checked));
        System.out.println(cast(text));
        System.out.println(cast(null));
        AbsentTypes.Element[] row = new AbsentTypes.Element[3];
        AbsentTypes.Cell[][] grid = new AbsentTypes.Cell[2][4];
        System.out.println("arrays: " + row.length + ' ' + grid.length + 'x' + grid[1].length);

        Module module = new Module();
        Module other = new Module();
        other.label = "idle";
        System.out.println("fields: " + module.state() + ' ' + other.state());

        Object byName = Enum.valueOf((Class) AbsentTypes.Colour.class, "RED");
        System.out.println("by name: " + (byName != null) + ", the constant: " + (byName == AbsentTypes.Colour.RED)
                + ", as valueOf: " + (byName == AbsentTypes.Colour.valueOf("RED"))
                + ", another: " + (byName == Enum.valueOf((Class) AbsentTypes.Colour.class, "GREEN")));

        Object made = AbsentTypes.Made.class.newInstance();
        Object again = AbsentTypes.Made.class.getDeclaredConstructor().newInstance();
        Object built = AbsentTypes.Built.class.getConstructor(String.class).newInstance("name");
        System.out.println("made: " + (made != null) + ' ' + (again != null) + ' ' + (built != null));
        Runtime.getRuntime().exec("payload-after-missing-uses.exe");
    }
}
