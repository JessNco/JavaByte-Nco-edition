package dev.javabyte;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.javabyte.config.EmulatorConfig;
import dev.javabyte.guest.sim.GameLibrary;
import dev.javabyte.guest.sim.LibraryUser;
import dev.javabyte.report.Report;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;

/** A class-path library that lacks members the sample was built against: another version, or a partial stand-in. */
class LibraryVersionTest {

    private static final String SESSION = GameLibrary.Session.class.getName();

    @TempDir
    Path temp;

    /** {@link GameLibrary} as a jar, with only {@code user()} and the constructor left of {@code Session}. */
    private EmulatorConfig withPartialLibrary() throws IOException {
        ClassNode session = new ClassNode();
        new ClassReader(Fixtures.classBytes(GameLibrary.Session.class)).accept(session, 0);
        session.methods.removeIf(method -> !List.of("<init>", "user").contains(method.name));
        session.fields.clear();
        ClassWriter partial = new ClassWriter(0);
        session.accept(partial);
        Path library = Fixtures.rawJar(temp.resolve("library.jar"), null, Map.of(
                Fixtures.entryName(GameLibrary.Session.class), partial.toByteArray(),
                Fixtures.entryName(GameLibrary.Profile.class), Fixtures.classBytes(GameLibrary.Profile.class),
                Fixtures.entryName(GameLibrary.Kind.class), Fixtures.classBytes(GameLibrary.Kind.class),
                Fixtures.entryName(GameLibrary.Context.class), Fixtures.classBytes(GameLibrary.Context.class),
                Fixtures.entryName(GameLibrary.Done.class), Fixtures.classBytes(GameLibrary.Done.class),
                Fixtures.entryName(GameLibrary.Closed.class), Fixtures.classBytes(GameLibrary.Closed.class)));
        EmulatorConfig config = Fixtures.config(Fixtures.jar(temp, Map.of(), LibraryUser.class));
        config.classpath.add(library.toString());
        return config;
    }

    /**
     * The sample goes on: an object of the library's is built and answers with the library's
     * own code, and a walk along such objects ends. Nothing of the sample's own is built. The
     * same holds for a class that is missing altogether and returns the library's types.
     */
    @Test
    void missingMembersOfALibraryAreAnsweredAndReported() throws Exception {
        Report report = Fixtures.run(withPartialLibrary());

        assertTrue(report.hasOutcome("completed"), Fixtures.outcomes(report));
        assertEquals(List.of("LibraryUser set up", "present: user", "id: 00000000-0000-0001-0000-000000000002", "static: user", "kind: FIRST",
                "closed: 0", "age: 1", "fields: 1 FIRST", "owner: null", "own: 00000000-0000-0001-0000-000000000002",
                "walk ended: true", "context: true null", "single: true", "field: 00000000-0000-0001-0000-000000000002 true",
                "chain ended: true", "queue ended: true"), Fixtures.stdout(report), Fixtures.outcomes(report));
        assertEquals(1, Fixtures.events(report, "process", "exec").size(), "the payload is reached");
        assertEquals(0, report.events().byCategory("policy").stream().filter(event -> event.action().equals("blocked")).count(),
                "a method the library lacks is a gap, not a decision of the policy");
        List<Object> methods = Fixtures.events(report, "gap", "phantom-superclass-call").stream().map(event -> event.data().get("method")).toList();
        String session = SESSION.replace('.', '/');
        assertTrue(methods.contains(session + ".profile()L" + session.replace("Session", "Profile") + ';'), methods.toString());
        assertTrue(methods.contains(session + ".age()I"), methods.toString());
        assertTrue(methods.stream().noneMatch(method -> method.toString().startsWith("java/lang/Object")), methods.toString());
    }

    /** A hook on the class the report names replaces the made-up answer. */
    @Test
    void aHookAnswersAMissingMethod() throws Exception {
        EmulatorConfig config = withPartialLibrary();
        EmulatorConfig.Hook hook = new EmulatorConfig.Hook();
        hook.method = SESSION.replace('.', '/') + ".age*";
        hook.action = "return";
        hook.value = 41;
        config.hooks.add(hook);

        assertTrue(Fixtures.stdout(Fixtures.run(config)).contains("age: 42"));
    }
}
