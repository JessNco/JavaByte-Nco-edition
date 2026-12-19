package dev.javabyte.guest.sim;

import java.nio.charset.StandardCharsets;

/**
 * Imitates the way samples really write their reconnaissance commands: through a shell, with
 * errors sent to the null device, chained, or asked of the registry and PowerShell instead of
 * {@code wmic}. Each must be answered as the plain command is.
 */
public final class ShellRecon {

    public static void main(String[] args) throws Exception {
        if (System.getProperty("os.name").startsWith("Windows")) {
            show("uuid", "cmd /c wmic csproduct get uuid 2>nul");
            show("chain", "cmd /c chcp 65001 >nul & whoami && hostname");
            show("guid", "reg query HKLM\\SOFTWARE\\Microsoft\\Cryptography /v MachineGuid");
            show("ps", "powershell", "-NoProfile", "-Command", "(Get-CimInstance Win32_ComputerSystemProduct).UUID");
            show("count", "cmd /c tasklist | find /c \"svchost\"");
            show("file", "cmd /c whoami > C:\\Users\\Public\\who.txt");
            show("lines", "cmd /c ver | find /c /v \"\"");
            show("bare", "whoami & hostname");
        } else {
            show("user", "/bin/sh", "-c", "whoami 2>/dev/null");
            show("uid", "bash", "-c", "id -u");
            show("both", "sh", "-c", "id -un && uname -s; hostname");
            show("split", "sh -c uname -a");
        }
    }

    private static void show(String label, String... command) throws Exception {
        Process process = command.length == 1 ? Runtime.getRuntime().exec(command[0]) : new ProcessBuilder(command).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        System.out.println(label + " [" + output.trim().replaceAll("\\s*[\\r\\n]+\\s*", " | ") + "]");
    }
}
