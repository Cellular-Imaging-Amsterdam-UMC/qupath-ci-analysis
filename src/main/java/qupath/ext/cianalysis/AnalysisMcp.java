package qupath.ext.cianalysis;

import com.google.gson.*;
import qupath.lib.gui.QuPathGUI;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.function.BiFunction;

final class AnalysisMcp implements AutoCloseable {
    @FunctionalInterface interface Handler { JsonElement call(String tool, JsonObject args) throws Exception; }
    private final AutoCloseable registration;

    private AnalysisMcp(AutoCloseable registration) { this.registration = registration; }

    static AnalysisMcp connect(QuPathGUI gui, Handler handler) throws IOException {
        try (var resource = AnalysisAssets.open("mcp-tools.json")) {
            var tools = JsonParser.parseString(new String(resource.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonArray();
            BiFunction<String, JsonObject, JsonElement> callback = (name, args) -> {
                try { return handler.call(name, args); }
                catch (RuntimeException e) { throw e; }
                catch (Exception e) { throw new IllegalStateException(e.getMessage(), e); }
            };
            var registration = (AutoCloseable)invoke("register", new Class<?>[] {String.class, JsonArray.class, BiFunction.class},
                    "analysis", tools, callback);
            invoke("start", new Class<?>[] {QuPathGUI.class}, gui);
            return new AnalysisMcp(registration);
        }
    }

    static javafx.beans.property.ReadOnlyStringProperty statusProperty() throws IOException {
        return (javafx.beans.property.ReadOnlyStringProperty)invoke("statusProperty", new Class<?>[0]);
    }
    static void log(String text) {
        try { invoke("log", new Class<?>[] {String.class}, text); }
        catch (IOException ignored) {}
    }
    boolean active() {
        try { return invoke("adapter", new Class<?>[0]) != null; }
        catch (IOException ignored) { return false; }
    }

    static void show(QuPathGUI gui) throws IOException { invoke("show", new Class<?>[] {QuPathGUI.class}, gui); }
    Path adapter() throws IOException { return requiredPath("adapter"); }
    Path descriptor() throws IOException { return requiredPath("descriptor"); }

    private static Path requiredPath(String method) throws IOException {
        var path = (Path)invoke(method, new Class<?>[0]);
        if (path == null) throw new IOException("Start CI MCP Server first.");
        return path;
    }

    private static Object invoke(String method, Class<?>[] args, Object... values) throws IOException {
        try {
            var type = Class.forName("qupath.ext.cimcp.CIMcpServer", true, AnalysisMcp.class.getClassLoader());
            return type.getMethod(method, args).invoke(null, values);
        } catch (ClassNotFoundException e) {
            throw new IOException("Install the separate CI MCP Server extension to enable Local MCP.", e);
        } catch (InvocationTargetException e) {
            throw new IOException(e.getCause().getMessage(), e.getCause());
        } catch (ReflectiveOperationException e) {
            throw new IOException("The installed CI MCP Server is incompatible.", e);
        }
    }

    @Override public void close() {
        try { registration.close(); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
}
