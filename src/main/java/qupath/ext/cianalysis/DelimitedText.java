package qupath.ext.cianalysis;

import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.PushbackReader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/** UTF-8 delimited text with quoted fields, embedded line breaks, and an optional BOM. */
final class DelimitedText {
    private static final int MAX_RECORD_LENGTH = 8 * 1024 * 1024;

    enum Separator {
        AUTO("Auto-detect", '\0'), COMMA("Comma", ','), TAB("Tab", '\t'), SEMICOLON("Semicolon", ';');

        final String label;
        final char character;

        Separator(String label, char character) {
            this.label = label;
            this.character = character;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    record Preview(Separator separator, List<String> columns) {}

    static Preview inspect(Path path, Separator preferred) throws IOException {
        if (preferred != Separator.AUTO)
            return new Preview(preferred, inspect(path, preferred.character));
        var matches = new ArrayList<Preview>();
        for (var option : List.of(Separator.COMMA, Separator.TAB, Separator.SEMICOLON)) {
            try {
                var columns = inspect(path, option.character);
                if (columns.size() > 1)
                    matches.add(new Preview(option, columns));
            } catch (IOException ignored) {
                // A file quoted for one delimiter can be invalid with a different delimiter.
            }
        }
        if (matches.size() > 1)
            throw new IOException("The delimiter is ambiguous. Choose Comma, Tab, or Semicolon.");
        if (!matches.isEmpty())
            return matches.getFirst();
        var fallback = outputSeparator(path) == '\t' ? Separator.TAB : Separator.COMMA;
        return new Preview(fallback, inspect(path, fallback.character));
    }

    private static List<String> inspect(Path path, char separator) throws IOException {
        try (var reader = new Reader(path, separator)) {
            var header = reader.header();
            for (int i = 0; i < 8; i++) {
                var row = reader.next();
                if (row == null)
                    break;
                requireWidth(header, row, reader.record);
            }
            return header;
        }
    }

    static char outputSeparator(Path path) {
        var name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".tsv") || name.endsWith(".txt") ? '\t' : ',';
    }

    static void requireWidth(List<String> header, List<String> row, long record) throws IOException {
        if (row.size() != header.size())
            throw new IOException("Record " + record + " has " + row.size() + " values. Expected " + header.size() + ".");
    }

    static void writeRow(Writer out, List<String> values, char separator) throws IOException {
        for (int i = 0; i < values.size(); i++) {
            if (i > 0)
                out.write(separator);
            var value = values.get(i);
            if (value == null)
                continue;
            if ((values.size() == 1 && value.isEmpty()) || value.indexOf(separator) >= 0 || value.indexOf('"') >= 0 ||
                    value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
                out.write('"');
                out.write(value.replace("\"", "\"\""));
                out.write('"');
            } else {
                out.write(value);
            }
        }
        out.write('\n');
    }

    static BufferedWriter writer(Path path) throws IOException {
        return Files.newBufferedWriter(path, StandardCharsets.UTF_8);
    }

    static final class Reader implements Closeable {
        private final PushbackReader input;
        private final char separator;
        long record;

        Reader(Path path, char separator) throws IOException {
            this.separator = separator;
            input = new PushbackReader(Files.newBufferedReader(path, StandardCharsets.UTF_8), 1);
            try {
                int first = input.read();
                if (first != -1 && first != '\ufeff')
                    input.unread(first);
            } catch (IOException error) {
                input.close();
                throw error;
            }
        }

        List<String> header() throws IOException {
            var columns = next();
            if (columns == null)
                throw new IOException("The file contains no header.");
            var names = new HashSet<String>();
            for (var title : columns) {
                if (title.isBlank())
                    throw new IOException("A column has no name.");
                if (!names.add(title))
                    throw new IOException("The column name is repeated: " + title);
            }
            return columns;
        }

        List<String> next() throws IOException {
            List<String> row;
            do {
                row = readRecord();
            } while (row != null && row.isEmpty());
            return row;
        }

        private List<String> readRecord() throws IOException {
            var row = new ArrayList<String>();
            var field = new StringBuilder();
            boolean quoted = false;
            boolean closedQuote = false;
            boolean started = false;
            int length = 0;
            for (int ch; (ch = input.read()) != -1;) {
                if (++length > MAX_RECORD_LENGTH)
                    throw invalid("record is too large");
                if (quoted) {
                    if (ch == '"') {
                        int following = input.read();
                        if (following == '"') {
                            field.append('"');
                        } else {
                            quoted = false;
                            closedQuote = true;
                            if (following != -1)
                                input.unread(following);
                        }
                    } else {
                        field.append((char) ch);
                    }
                } else if (ch == separator) {
                    row.add(field.toString());
                    field.setLength(0);
                    closedQuote = false;
                    started = true;
                } else if (ch == '\r' || ch == '\n') {
                    if (ch == '\r') {
                        int following = input.read();
                        if (following != -1 && following != '\n')
                            input.unread(following);
                    }
                    record++;
                    if (started)
                        row.add(field.toString());
                    return row;
                } else if (closedQuote) {
                    throw invalid("unexpected character after the closing quote");
                } else if (ch == '"' && field.isEmpty()) {
                    quoted = true;
                    started = true;
                } else {
                    field.append((char) ch);
                    started = true;
                }
            }
            if (quoted)
                throw invalid("missing closing quote");
            if (!started)
                return null;
            record++;
            row.add(field.toString());
            return row;
        }

        private IOException invalid(String message) {
            return new IOException("Delimited text record " + (record + 1) + ": " + message + ".");
        }

        @Override
        public void close() throws IOException {
            input.close();
        }
    }
}
