package dev.javabyte.cli;

import dev.javabyte.RunControl;
import dev.javabyte.RunListener;
import java.io.Console;

/**
 * Asks a run's questions of the person at the terminal, when the run was started by hand
 * without {@code --control}. Anything but {@code y} or {@code yes} is a no, and so is the end
 * of input.
 */
final class ConsoleAsker implements RunListener {

    private final Console console;
    private final RunControl control;

    ConsoleAsker(Console console, RunControl control) {
        this.console = console;
        this.control = control;
    }

    @Override
    public void question(Question question) {
        // Reading waits for the person, and a listener must return at once.
        Thread reader = new Thread(() -> {
            String line;
            synchronized (console) {
                console.writer().println("Question: " + QuestionPrinter.wording(question));
                console.writer().print("Allow it? [y/N] ");
                console.writer().flush();
                line = console.readLine();
            }
            String answer = line == null ? "" : line.trim();
            control.answer(question.id(), answer.equalsIgnoreCase("y") || answer.equalsIgnoreCase("yes"));
        }, "javabyte-question");
        reader.setDaemon(true);
        reader.start();
    }
}
