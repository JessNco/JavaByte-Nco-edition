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
        switch (question.kind()) {
            case "remote-jar-download":
                return "the sample wants the archive at " + subject + " (a remote jar link). Allowing it DOWNLOADS the "
                        + "archive from that server over the real internet: the server sees this computer's address.";
            case "remote-jar-simulated":
                return "the sample wants the archive at " + subject + " (a remote jar link). It would come from the "
                        + "web answers in your config; nothing is sent.";
            default:
                return question.kind() + ": " + subject + ".";
        }
    }
}
