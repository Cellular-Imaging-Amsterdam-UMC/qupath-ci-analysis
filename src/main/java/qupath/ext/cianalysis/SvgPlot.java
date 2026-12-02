package qupath.ext.cianalysis;

import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.DataFormat;

import javax.xml.XMLConstants;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Locale;

final class SvgPlot {
    static final String MIME = "image/svg+xml";
    private static final long MAX_BYTES = 16L * 1024 * 1024;

    static boolean isSvg(Path path) {
        return path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".svg");
    }

    static void validate(Path path) throws IOException {
        requireSize(path);
        var factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        try (var stream = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            var reader = factory.createXMLStreamReader(stream);
            try {
                boolean root = false;
                while (reader.hasNext()) {
                    if (reader.next() == XMLStreamConstants.START_ELEMENT && !root) {
                        root = true;
                        if (!"svg".equals(reader.getLocalName()) || !"http://www.w3.org/2000/svg".equals(reader.getNamespaceURI()))
                            throw new IOException("Expected an SVG document.");
                    }
                }
                if (!root)
                    throw new IOException("Expected an SVG document.");
            } finally {
                reader.close();
            }
        } catch (XMLStreamException error) {
            throw new IOException("SVG plots must be well-formed UTF-8 documents.", error);
        }
    }

    static byte[] bytes(Path path) throws IOException {
        requireSize(path);
        return Files.readAllBytes(path);
    }

    static byte[] export(AnalysisResults.Item item, int width, int height) throws IOException {
        if (item.svg() != null)
            return bytes(item.svg());
        var png = item.path();
        if (width <= 0 || height <= 0)
            throw new IOException("The PNG plot dimensions are unavailable.");
        long maxPngBytes = (MAX_BYTES - 1024) * 3 / 4;
        if (Files.size(png) > maxPngBytes)
            throw new IOException("Embedding this PNG exceeds the 16 MiB SVG plot limit.");
        var encoded = Base64.getEncoder().encodeToString(Files.readAllBytes(png));
        return String.format(Locale.ROOT, """
                <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink"
                     width="%1$d" height="%2$d" viewBox="0 0 %1$d %2$d">
                  <image width="%1$d" height="%2$d" xlink:href="data:image/png;base64,%3$s"/>
                </svg>
                """, width, height, encoded).getBytes(StandardCharsets.UTF_8);
    }

    static boolean copy(byte[] bytes) {
        var format = DataFormat.lookupMimeType(MIME);
        if (format == null)
            format = new DataFormat(MIME);
        var content = new ClipboardContent();
        content.put(format, ByteBuffer.wrap(bytes));
        content.putString(new String(bytes, StandardCharsets.UTF_8));
        return Clipboard.getSystemClipboard().setContent(content);
    }

    private static void requireSize(Path path) throws IOException {
        if (Files.size(path) > MAX_BYTES)
            throw new IOException("The SVG exceeds the 16 MiB plot limit.");
    }
}
