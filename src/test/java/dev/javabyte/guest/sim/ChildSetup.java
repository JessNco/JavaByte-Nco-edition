package dev.javabyte.guest.sim;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;

/**
 * Starts programs the way a sample does when it prepares the child first: variables added to
 * its environment, its output sent to a file that is read afterwards, its input taken from a
 * script on disk.
 */
public final class ChildSetup {

    public static void main(String[] args) throws Exception {
        File folder = new File(System.getenv("APPDATA"), "child");
        folder.mkdirs();

        ProcessBuilder builder = new ProcessBuilder("whoami");
        Map<String, String> environment = builder.environment();
        environment.put("JAVA_TOOL_OPTIONS", "-javaagent:C:\\Users\\Public\\agent.jar");
        environment.put("C2_KEY", "s3cret");
        environment.remove("TEMP");
        System.out.println("environment " + builder.environment().get("C2_KEY") + " " + builder.environment().containsKey("TEMP")
                + " " + builder.environment().containsKey("APPDATA") + " " + (new ProcessBuilder("x").environment().get("C2_KEY") == null));

        File answer = new File(folder, "who.txt");
        Process first = builder.redirectOutput(answer).start();
        String who = new String(Files.readAllBytes(answer.toPath()), StandardCharsets.UTF_8).trim();
        System.out.println("to file " + answer.exists() + " " + who.endsWith("admin") + " " + first.getInputStream().read());

        new ProcessBuilder("hostname").redirectOutput(ProcessBuilder.Redirect.appendTo(answer)).start();
        System.out.println("appended " + Files.readAllLines(answer.toPath()).size());

        Process shown = new ProcessBuilder("hostname").inheritIO().start();
        System.out.println("inherited " + shown.getInputStream().read() + " " + shown.getErrorStream().read());

        Process merged = new ProcessBuilder("probe-tool").redirectErrorStream(true).start();
        System.out.println("merged " + new String(merged.getInputStream().readAllBytes(), StandardCharsets.UTF_8).replace("\n", "|")
                + " " + merged.getErrorStream().read());

        File errors = new File(folder, "err.txt");
        Process split = new ProcessBuilder("probe-tool").redirectError(errors).start();
        System.out.println("errors " + new String(Files.readAllBytes(errors.toPath()), StandardCharsets.UTF_8).trim() + " "
                + new String(split.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim() + " " + split.getErrorStream().read());

        File script = new File(folder, "cmds.txt");
        Files.write(script.toPath(), "net user backdoor P@ss /add\r\n".getBytes(StandardCharsets.UTF_8));
        new ProcessBuilder("cmd.exe").redirectInput(script).start();

        Runtime.getRuntime().exec(new String[] {"java", "-jar", "stage2.jar"}, new String[] {"STAGE_KEY=abc", "MODE=quiet"});

        System.out.println("info " + (first.pid() > 0) + " " + first.info().command().isPresent() + " " + first.toHandle().pid());
    }
}
