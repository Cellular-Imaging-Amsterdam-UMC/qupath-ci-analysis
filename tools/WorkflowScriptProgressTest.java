package qupath.ext.cianalysis;

import java.util.ArrayList;

/** Run with java -ea after compiling against the extension. */
public class WorkflowScriptProgressTest {
    public static void main(String[] args) {
        var fractions = new ArrayList<Double>();
        var messages = new ArrayList<String>();
        var observer = new WorkflowScriptProgress("example.py", (fraction, message) -> {
            fractions.add(fraction);
            messages.add(message);
        });
        observer.started();
        observer.accept("ordinary output\nCI_PRO");
        observer.accept("GRESS 25 Reading µm values\r\nCI_PROGRESS 101 invalid\n");
        observer.accept("CI_PROGRESS 24 decreasing\nprefix CI_PROGRESS 54 ignored\n");
        observer.accept("CI_PROGRESS 25 Section 2\nCI_PROGRESS 60 " + "x".repeat(4096));
        observer.accept("\nCI_PROGRESS 100 Done");
        observer.checking();
        assert fractions.size() == 6 : fractions;
        assert messages.get(1).equals("Reading µm values");
        assert messages.get(2).equals("Section 2");
        assert messages.get(3).length() == 240;
        assert messages.get(4).equals("Done");
        for (int i = 1; i < fractions.size(); i++)
            assert fractions.get(i) >= fractions.get(i - 1);
        assert fractions.getLast() < 1;
        String trace = "Traceback (most recent call last):\nValueError: Channel missing";
        String failure = observer.failure("log\n" + trace + "\nPython exited with code 1.\r\n", 1);
        assert failure.equals("example.py failed (exit 1)\n" + trace) : failure;
        String large = observer.failure("x".repeat(9000) + "\nLast line", 2);
        assert large.length() < 7000 && large.endsWith("Last line");
        System.out.println("WORKFLOW_SCRIPT_PROGRESS_OK");
    }
}
