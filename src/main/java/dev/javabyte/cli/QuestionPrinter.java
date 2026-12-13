package dev.javabyte.cli;

import dev.javabyte.RunListener;
import dev.javabyte.report.Text;
import java.io.PrintStream;

/**
 * Shows a run's questions on standard error, for a run that takes commands on standard input
 * but writes no event stream. What is asked about is text from the sample, so it is printed
 * with control characters made visible: it cannot move the cursor or forge a second line.
 */
final class QuestionPrinter implements RunListener {

    private final PrintStream err;

    QuestionPrinter(PrintStream err) {
        this.err = err;
    }

    @Override
    public void question(Question question) {
        err.println("Question " + question.id() + ": " + wording(question) + " Answer 'allow " + question.id()
                + "' or 'deny " + question.id() + "'.");
    }

    /** The question in words. A kind this version does not know is shown as it is. */
    static String wording(Question question) {
        String subject = Text.visible(question.subject());
        return "remote-jar".equals(question.kind())
                ? "the sample wants the archive at " + subject + " (a remote jar link). It would come from the "
                        + "web answers in your config, not from the internet."
                : question.kind() + ": " + subject + ".";
    }
}
