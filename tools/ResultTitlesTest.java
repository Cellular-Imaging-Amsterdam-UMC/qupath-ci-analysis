package qupath.ext.cianalysis;

import com.google.gson.JsonObject;

/** Check both the workflow API and the source markers in saved archives. */
public class ResultTitlesTest {
    private static void expect(JsonObject request, String label, String expected) {
        String actual = WorkflowResultsDialog.title(request, label);
        if (!expected.equals(actual)) throw new AssertionError(actual + " instead of " + expected);
    }

    public static void main(String[] args) {
        expect(new JsonObject(), null, "Script Results");
        expect(new JsonObject(), "CI Trackastra", "CI Trackastra · Results");
        for (String[] row : new String[][]{
                {"charts", "Interactive Analysis"}, {"tracking", "CI Trackastra"},
                {"comparison_steps", "Compare Segmentations"}}) {
            var request = new JsonObject();
            request.add(row[0], new JsonObject());
            // A re-used node ID may now belong to a different step.
            expect(request, "Other", row[1] + " · Results");
            expect(request, null, row[1] + " · Results");
        }
        var report = new JsonObject();
        report.addProperty("report_type", "PLATE");
        expect(report, null, "Plate Analysis · Results");
        report.addProperty("report_type", "TRACK");
        expect(report, null, "Track Analysis · Results");
        System.out.println("RESULT_TITLES_OK");
    }
}
