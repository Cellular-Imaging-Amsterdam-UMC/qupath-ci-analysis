package qupath.ext.cianalysis;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

record TablePreview(List<String> columns, List<List<String>> rows, boolean moreRows, boolean moreColumns) {
    private static final int LIMIT_ROWS = 1_000;
    private static final int LIMIT_COLUMNS = 200;

    static TablePreview read(Path path) throws IOException {
        try (var reader = new DelimitedText.Reader(path, DelimitedText.outputSeparator(path))) {
            var header = reader.header();
            int columns = Math.min(LIMIT_COLUMNS, header.size());
            var rows = new ArrayList<List<String>>();
            boolean moreRows = false;
            for (List<String> row; (row = reader.next()) != null;) {
                DelimitedText.requireWidth(header, row, reader.record);
                if (rows.size() >= LIMIT_ROWS) {
                    moreRows = true;
                    break;
                }
                rows.add(List.copyOf(row.subList(0, columns)));
            }
            return new TablePreview(List.copyOf(header.subList(0, columns)), List.copyOf(rows), moreRows, header.size() > columns);
        }
    }

    static void save(Path source, Path target) throws IOException {
        save(source, target, () -> {});
    }

    static void save(Path source, Path target, Runnable checkCancelled) throws IOException {
        try (var reader = new DelimitedText.Reader(source, DelimitedText.outputSeparator(source));
             var writer = DelimitedText.writer(target)) {
            var header = reader.header();
            char separator = DelimitedText.outputSeparator(target);
            DelimitedText.writeRow(writer, header, separator);
            for (List<String> row; (row = reader.next()) != null;) {
                checkCancelled.run();
                DelimitedText.requireWidth(header, row, reader.record);
                DelimitedText.writeRow(writer, row, separator);
            }
        }
    }

    String clipboard(List<List<String>> selected) {
        var text = new StringWriter();
        try {
            DelimitedText.writeRow(text, columns, '\t');
            for (var row : selected)
                DelimitedText.writeRow(text, row, '\t');
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
        return text.toString();
    }
}
