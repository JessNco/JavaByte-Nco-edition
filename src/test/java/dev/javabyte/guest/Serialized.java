package dev.javabyte.guest;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Externalizable;
import java.io.IOException;
import java.io.InputStream;
import java.io.ObjectInput;
import java.io.ObjectInputStream;
import java.io.ObjectOutput;
import java.io.ObjectOutputStream;
import java.io.ObjectStreamClass;
import java.io.OutputStream;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Java serialization of a program's own classes: every line printed, the bytes of each stream
 * included, must be what a real JVM prints. Covers plain classes with every field type, a
 * superclass that is not serializable, cycles, enums, writeObject/readObject,
 * writeReplace/readResolve, Externalizable, subclasses of JDK collections and exceptions,
 * objects inside JDK collections, back references, reset and writeUnshared, subclasses of the
 * two streams, and streams that do not fit the class (another serialVersionUID, an unknown
 * class, a class that is not serializable, a renamed field, a missing enum constant, an
 * object of the wrong type for its field, and class names of the emulator itself).
 */
public class Serialized {
    static class Base { int baseVal = 7; String baseName = "base"; Base() { baseVal = 11; } }
    static class Plain extends Base implements Serializable {
        private static final long serialVersionUID = 42L;
        int a = 1; long b = 2L; boolean c = true; byte d = 3; char e = 'x'; short f = 4; float g = 1.5f; double h = 2.5;
        String s = "str"; transient String t = "transient"; int[] arr = {1, 2, 3}; Plain next; Object any; List<Object> list = new ArrayList<>();
        Color color = Color.GREEN; static int st = 9;
    }
    static class NoUid implements Serializable { String name; int n; NoUid(String name, int n) { this.name = name; this.n = n; }
        public String toString() { return "NoUid(" + name + "," + n + ")"; } private void helper() {} static { System.getProperty("x"); } }
    enum Color { RED, GREEN { @Override String nice() { return "g"; } }, BLUE; String nice() { return name().toLowerCase(); } }
    static class Custom implements Serializable {
        private static final long serialVersionUID = 5L;
        String user; transient String password; int count;
        private void writeObject(ObjectOutputStream out) throws IOException {
            count++; out.defaultWriteObject(); out.writeUTF(new StringBuilder(password).reverse().toString()); out.writeInt(77); out.writeObject(new NoUid("in", 1));
        }
        private void readObject(ObjectInputStream in) throws IOException, ClassNotFoundException {
            in.defaultReadObject(); password = new StringBuilder(in.readUTF()).reverse().toString(); count += in.readInt(); Object o = in.readObject(); user = user + "/" + o;
        }
    }
    static class Single implements Serializable {
        static final Single INSTANCE = new Single("one"); final String id; Single(String id) { this.id = id; }
        private Object readResolve() { return INSTANCE; }
    }
    static class Proxyed implements Serializable {
        String v; Proxyed(String v) { this.v = v; }
        private Object writeReplace() { return new Ser(v); }
        static class Ser implements Serializable { String v; Ser(String v) { this.v = v; } private Object readResolve() { return new Proxyed(v + "!"); } }
    }
    public static class Ext implements Externalizable {
        String k; int n; boolean viaCtor;
        public Ext() { viaCtor = true; }
        public void writeExternal(ObjectOutput out) throws IOException { out.writeUTF(k); out.writeInt(n); out.writeObject(new NoUid("ext", n)); }
        public void readExternal(ObjectInput in) throws IOException, ClassNotFoundException { k = in.readUTF(); n = in.readInt(); k += in.readObject(); }
    }
    static class MyList extends ArrayList<Object> { String tag = "tag"; }
    static class MyEx extends Exception { int code; MyEx(String m, int code) { super(m); this.code = code; } }
    static class NotSer { int q; }
    static class Holder implements Serializable { Object o; }
    static class Node implements Serializable { String n; Node parent; List<Node> kids = new ArrayList<>(); Node(String n) { this.n = n; } }

    static class A implements Serializable {
        private static final long serialVersionUID = 1L; int a = 1; String as = "A";
        private void writeObject(ObjectOutputStream o) throws IOException { as = as + "+w"; o.defaultWriteObject(); o.writeByte(9); }
        private void readObject(ObjectInputStream i) throws IOException, ClassNotFoundException { i.defaultReadObject(); a += i.readByte(); }
    }
    static class B extends A { private static final long serialVersionUID = 2L; int b = 2; transient int tb = 5; Object self; B() { self = this; } }
    static class C extends B { String c = "C"; private Object readResolve() { c = c + "!"; return this; } }
    static class Run implements Runnable { int r = 3; Run() { r = 33; } public void run() {} }
    static class SerRun extends Run implements Serializable { int s = 4; }
    static class NoCtorBase { int z; NoCtorBase(int z) { this.z = z; } }
    static class NoCtor extends NoCtorBase implements Serializable { NoCtor() { super(1); } }
    static class Cmd implements Serializable { private static final long serialVersionUID = 7L; String op; byte[] data; Map<String, Object> args = new LinkedHashMap<>(); Kind kind = Kind.EXEC; Cmd(String op) { this.op = op; } }
    enum Kind { PING, EXEC }
    static class Typed implements Serializable { private static final long serialVersionUID = 1L; String s = "text"; Typed peer; }
    static class Loose implements Serializable { private static final long serialVersionUID = 1L; Object s = Integer.valueOf(7); Object peer = "not a Typed"; }

    static class Tagging extends ObjectOutputStream {
        Tagging(OutputStream o) throws IOException { super(o); }
        @Override protected void writeStreamHeader() throws IOException { super.writeStreamHeader(); }
        @Override protected void annotateClass(Class<?> c) throws IOException { writeUTF("tag:" + c.getName()); }
    }
    static class Resolving extends ObjectInputStream {
        List<String> seen = new ArrayList<>();
        Resolving(InputStream i) throws IOException { super(i); }
        @Override protected Class<?> resolveClass(ObjectStreamClass d) throws IOException, ClassNotFoundException {
            seen.add(d.getName()); readUTF();
            try { return Class.forName(d.getName(), false, Serialized.class.getClassLoader()); } catch (ClassNotFoundException e) { return super.resolveClass(d); }
        }
    }
    static String hex(byte[] b) { StringBuilder sb = new StringBuilder(); for (byte x : b) sb.append(String.format("%02x", x)); return sb.toString(); }

    interface Maker { Object make() throws Exception; }
    interface Show { String show(Object o) throws Exception; }

    static void test(String label, Maker m, Show show) {
        byte[] bytes;
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            ObjectOutputStream oo = new ObjectOutputStream(bo);
            oo.writeObject(m.make());
            oo.close();
            bytes = bo.toByteArray();
            System.out.println(label + " bytes " + bytes.length + " " + hex(bytes));
        } catch (Throwable t) { System.out.println(label + " write ! " + t); return; }
        try {
            Object back = new ObjectInputStream(new ByteArrayInputStream(bytes)).readObject();
            System.out.println(label + " read " + show.show(back));
        } catch (Throwable t) { System.out.println(label + " read ! " + t); }
    }

    static void first() throws Exception {
        test("plain", () -> { Plain p = new Plain(); p.a = 100; p.baseVal = 99; p.t = "changed"; p.next = new Plain(); p.next.next = p; p.any = new NoUid("any", 3); p.list.add(new NoUid("l", 4)); p.list.add(p); p.list.add(Color.BLUE); return p; },
            o -> { Plain p = (Plain) o; return p.a + " " + p.b + " " + p.c + " " + p.d + " " + p.e + " " + p.f + " " + p.g + " " + p.h + " " + p.s + " " + p.t + " " + Arrays.toString(p.arr) + " " + (p.next.next == p) + " " + p.any + " " + p.list.get(0) + " " + (p.list.get(1) == p) + " " + p.list.get(2) + " " + p.color + " " + p.color.nice() + " base=" + p.baseVal + "," + p.baseName + " " + p.getClass().getName(); });
        test("nouid", () -> new NoUid("n", 5), o -> o.toString());
        test("enum", () -> Color.GREEN, o -> o + " " + (o == Color.GREEN) + " " + ((Color) o).nice());
        test("custom", () -> { Custom c = new Custom(); c.user = "u"; c.password = "secret"; return c; }, o -> { Custom c = (Custom) o; return c.user + " " + c.password + " " + c.count; });
        test("single", () -> new Single("two"), o -> ((Single) o).id + " " + (o == Single.INSTANCE));
        test("holder-single", () -> { Holder h = new Holder(); h.o = new Single("x"); return h; }, o -> "" + (((Holder) o).o == Single.INSTANCE));
        test("proxyed", () -> new Proxyed("pv"), o -> o.getClass().getName() + " " + ((Proxyed) o).v);
        test("ext", () -> { Ext e = new Ext(); e.k = "key"; e.n = 9; e.viaCtor = false; return e; }, o -> { Ext e = (Ext) o; return e.k + " " + e.n + " " + e.viaCtor; });
        test("mylist", () -> { MyList l = new MyList(); l.add("a"); l.add(new NoUid("z", 1)); l.tag = "T"; return l; }, o -> { MyList l = (MyList) o; return l + " " + l.tag + " " + l.size(); });
        // The bytes of an exception hold its stack trace, which is not compared here.
        System.out.println("myex " + ((MyEx) de(ser(new MyEx("boom", 3)))).code + " " + de(ser(new MyEx("boom", 3))));
        test("notser", () -> new NotSer(), o -> "?");
        test("holder-notser", () -> { Holder h = new Holder(); h.o = new NotSer(); return h; }, o -> "?");
        test("array", () -> new Object[] { new NoUid("a0", 0), null, new int[] {1} }, o -> Arrays.toString((Object[]) o).replaceAll("@.*", ""));
        test("map", () -> { Map<Object, Object> m = new HashMap<>(); m.put("k", new NoUid("mv", 2)); m.put(Color.RED, new ArrayList<>(Arrays.asList(new NoUid("x", 1)))); return m; }, o -> ((Map<?, ?>) o).size() + " " + ((Map<?, ?>) o).get("k") + " " + ((Map<?, ?>) o).get(Color.RED));
        test("tree", () -> { Node r = new Node("r"); Node k = new Node("k"); k.parent = r; r.kids.add(k); return r; }, o -> { Node r = (Node) o; return r.n + " " + r.kids.get(0).n + " " + (r.kids.get(0).parent == r); });
        // stream over file + unshared + reset
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        ObjectOutputStream oo = new ObjectOutputStream(bo);
        NoUid u = new NoUid("u", 1);
        oo.writeObject(u); u.n = 2; oo.writeObject(u); oo.reset(); oo.writeObject(u); oo.writeUnshared(u); oo.writeInt(5); oo.writeObject("end"); oo.flush();
        System.out.println("multi bytes " + hex(bo.toByteArray()));
        ObjectInputStream oi = new ObjectInputStream(new ByteArrayInputStream(bo.toByteArray()));
        Object a = oi.readObject(), b = oi.readObject(), c = oi.readObject(), d = oi.readUnshared();
        System.out.println("multi read " + a + " " + (a == b) + " " + c + " " + d + " " + oi.readInt() + " " + oi.readObject());
        System.out.println("osc " + ObjectStreamClass.lookup(NoUid.class).getSerialVersionUID() + " " + ObjectStreamClass.lookup(Plain.class).getName() + " " + ObjectStreamClass.lookup(NotSer.class));
    }
    static byte[] ser(Object o) throws IOException { ByteArrayOutputStream bo = new ByteArrayOutputStream(); ObjectOutputStream oo = new ObjectOutputStream(bo); oo.writeObject(o); oo.close(); return bo.toByteArray(); }
    static Object de(byte[] b) throws Exception { return new ObjectInputStream(new ByteArrayInputStream(b)).readObject(); }
    static byte[] unhex(String s) { byte[] b = new byte[s.length() / 2]; for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16); return b; }

    static void second() throws Exception {
        try { C c = new C(); c.a = 10; c.b = 20; c.tb = 6; byte[] b = ser(c); System.out.println("chain " + hex(b)); C r = (C) de(b);
            System.out.println("chain read " + r.a + " " + r.as + " " + r.b + " " + r.tb + " " + (r.self == r) + " " + r.c + " " + c.as + " " + (r instanceof B) + " " + r.getClass().getSuperclass().getName()); } catch (Throwable t) { System.out.println("chain ! " + t); }
        try { SerRun s = new SerRun(); s.r = 5; s.s = 6; byte[] b = ser(s); System.out.println("serrun " + hex(b)); SerRun r = (SerRun) de(b); System.out.println("serrun read " + r.r + " " + r.s); } catch (Throwable t) { System.out.println("serrun ! " + t); }
        try { byte[] b = ser(new NoCtor()); System.out.println("noctor " + hex(b)); de(b); System.out.println("noctor read ok"); } catch (Throwable t) { System.out.println("noctor ! " + t); }
        try { ByteArrayOutputStream bo = new ByteArrayOutputStream(); Tagging t = new Tagging(bo); t.writeObject(new Cmd("x")); t.writeObject(Kind.PING); t.close(); System.out.println("tagging " + hex(bo.toByteArray()));
            Resolving r = new Resolving(new ByteArrayInputStream(bo.toByteArray())); Cmd c = (Cmd) r.readObject(); Object k = r.readObject(); System.out.println("resolving " + c.op + " " + c.kind + " " + k + " " + r.seen); } catch (Throwable t) { System.out.println("tagging ! " + t); }
        // stream written by another version of the class: wrong serialVersionUID, unknown class, extra and missing fields
        String cmd = hex(ser(new Cmd("orig")));
        try { de(unhex(cmd.replace("0000000000000007", "0000000000000008"))); } catch (Throwable t) { System.out.println("suid ! " + t); }
        try { de(unhex(cmd.replace(hex("Serialized$Cmd".getBytes()), hex("Serialized$Cmx".getBytes())))); } catch (Throwable t) { System.out.println("unknown ! " + t); }
        try { de(unhex(cmd.replace(hex("Serialized$Cmd".getBytes()), hex("Serialized$Run".getBytes())))); } catch (Throwable t) { System.out.println("notser ! " + t); }
        try { Cmd c = (Cmd) de(unhex(cmd.replace(hex("\u0002op".getBytes()), hex("\u0002oq".getBytes())))); System.out.println("renamed field " + c.op + " " + c.kind + " " + c.args); } catch (Throwable t) { System.out.println("renamed ! " + t); }
        try { de(unhex(hex(ser(Kind.EXEC)).replace(hex("EXEC".getBytes()), hex("EXEX".getBytes())))); } catch (Throwable t) { System.out.println("enum const ! " + t); }
        // a stream whose objects do not fit the fields' types, and streams that name classes of the tool that reads them
        try { de(unhex(hex(ser(new Loose())).replace(hex("Serialized$Loose".getBytes()), hex("Serialized$Typed".getBytes())))); System.out.println("confused read"); } catch (Throwable t) { System.out.println("confused ! " + t); }
        for (String cls : new String[] {"dev.javabyte.env.SimFile", "dev.javabyte.model.PlainObject", "dev.javabyte.shell.gen.s0.Serialized$Typed", "org.objectweb.asm.Type", "java.io.File"}) {
            try { ByteArrayOutputStream bo = new ByteArrayOutputStream(); java.io.DataOutputStream d = new java.io.DataOutputStream(bo); d.writeShort(0xaced); d.writeShort(5); d.writeByte(0x73); d.writeByte(0x72); d.writeUTF(cls); d.writeLong(1); d.writeByte(2); d.writeShort(0); d.writeByte(0x78); d.writeByte(0x70);
                System.out.println("crafted " + cls + " -> " + de(bo.toByteArray()).getClass().getName()); } catch (Throwable t) { System.out.println("crafted " + cls + " ! " + t.getClass().getName()); }
        }
    }

    public static void main(String[] args) throws Exception {
        first();
        second();
    }
}
