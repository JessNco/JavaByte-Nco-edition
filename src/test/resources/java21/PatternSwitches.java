import java.util.ArrayList;
import java.util.List;

/**
 * Switches that need Java 21: type patterns, record patterns, guards, {@code case null} and
 * enum constants among patterns. The build compiles for Java 17, so this file is a test
 * resource that {@code ModernJdkTest} compiles itself when the JDK running the tests is 21 or
 * later. It prints the same on a real JVM and in the emulator.
 */
public class PatternSwitches {
    enum E { A, B, C }
    enum Op { PLUS { int f() { return 1; } }, MINUS { int f() { return 2; } }; abstract int f(); }
    sealed interface Shape permits Circle, Square, Pair {}
    record Circle(int r) implements Shape {}
    record Square(int s) implements Shape {}
    record Pair(Shape a, Shape b) implements Shape {}
    sealed interface Cmd permits E2, Lit {}
    enum E2 implements Cmd { X, Y }
    record Lit(String s) implements Cmd {}

    static String es(E e) { return switch (e) { case A -> "a"; case null -> "null"; default -> "other"; }; }
    static String ts(Object o) {
        return switch (o) {
            case null -> "N";
            case String s when s.length() > 3 -> "LS" + s;
            case String s -> "S" + s;
            case Integer i when i > 10 -> "BI" + i;
            case Integer i -> "I" + i;
            case Double d -> "D" + d;
            case int[] a -> "IA" + a.length;
            case E e -> "E" + e;
            case List<?> l -> "L" + l.size();
            default -> "dflt";
        };
    }
    static String shape(Shape s) {
        return switch (s) {
            case Circle c when c.r() == 0 -> "dot";
            case Circle(int r) -> "one" + r;
            case Square(int x) -> "two" + x;
            case Pair(Circle(int r), Square q) -> "cs" + r + q.s();
            case Pair(Shape a, Shape b) -> "pair(" + shape(a) + "," + shape(b) + ")";
        };
    }
    static String cmd(Cmd c) {
        return switch (c) {
            case E2.X -> "x";
            case Lit(String s) when s.isEmpty() -> "empty";
            case E2.Y -> "y";
            case Lit l -> "lit" + l.s();
        };
    }
    static String ints(Integer i) {
        return switch (i) { case 1 -> "one"; case 2 -> "two"; case Integer j when j < 0 -> "neg"; case Integer j -> "n" + j; };
    }
    static String chars(Character c) {
        return switch (c) { case 'a' -> "A"; case Character d when Character.isDigit(d) -> "digit"; case Character d -> "c" + d; };
    }
    static String strs(String s) {
        return switch (s) { case "hello" -> "hi"; case String t when t.isBlank() -> "blank"; case String t -> "s" + t.length(); };
    }
    static String ops(Op o) {
        return switch (o) { case PLUS -> "+" + o.f(); case null -> "nil"; case MINUS -> "-" + o.f(); };
    }
    static String mixedEnum(E e) {
        return switch (e) { case A -> "A"; case E x when x.ordinal() == 2 -> "third"; case B -> "B"; case E x -> "?"; };
    }
    public static void main(String[] args) {
        System.out.println(es(E.A) + es(E.C) + es(null));
        System.out.println(ts("x") + ts("long one") + ts(5) + ts(50) + ts(1.5) + ts(null) + ts(new int[3]) + ts(E.B) + ts(new ArrayList<>(List.of(1, 2))) + ts('c'));
        System.out.println(shape(new Circle(0)) + shape(new Circle(1)) + shape(new Square(2)) + shape(new Pair(new Circle(3), new Square(4)))
                + shape(new Pair(new Square(5), new Circle(0))));
        System.out.println(cmd(E2.X) + cmd(E2.Y) + cmd(new Lit("")) + cmd(new Lit("z")));
        System.out.println(ints(1) + ints(2) + ints(-4) + ints(9));
        System.out.println(chars('a') + chars('7') + chars('q'));
        System.out.println(strs("hello") + strs("  ") + strs("other"));
        System.out.println(ops(Op.PLUS) + ops(Op.MINUS) + ops(null));
        System.out.println(mixedEnum(E.A) + mixedEnum(E.B) + mixedEnum(E.C));
        try { shape(null); } catch (NullPointerException e) { System.out.println("npe"); }
    }
}
