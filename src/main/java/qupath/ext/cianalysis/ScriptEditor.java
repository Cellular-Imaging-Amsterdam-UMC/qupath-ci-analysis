package qupath.ext.cianalysis;

import javafx.animation.PauseTransition;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.util.Duration;
import org.fxmisc.richtext.CodeArea;
import org.fxmisc.richtext.LineNumberFactory;
import org.fxmisc.richtext.model.StyleSpansBuilder;

import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;

final class ScriptEditor extends CodeArea {
    private static final Pattern PYTHON = Pattern.compile(
            "(?<comment>#[^\\n]*)"
                    + "|(?<string>\"\"\"[\\s\\S]*?\"\"\"|'''[\\s\\S]*?'''|\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*')"
                    + "|(?<keyword>\\b(?:and|as|assert|async|await|break|class|continue|def|del|elif|else|except|"
                    + "False|finally|for|from|global|if|import|in|is|lambda|None|nonlocal|not|or|pass|raise|"
                    + "return|True|try|while|with|yield)\\b)"
                    + "|(?<number>\\b\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?\\b)");
    private static final Pattern R = Pattern.compile(
            "(?<comment>#[^\\n]*)"
                    + "|(?<string>\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*'|`[^`\\n]*`)"
                    + "|(?<keyword>\\b(?:if|else|repeat|while|function|for|in|next|break|TRUE|FALSE|NULL|Inf|NaN|NA)\\b)"
                    + "|(?<number>\\b\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?L?\\b)");
    private static final Pattern GROOVY = Pattern.compile(
            "(?<comment>//[^\\n]*|/\\*[\\s\\S]*?\\*/)"
                    + "|(?<string>\"\"\"[\\s\\S]*?\"\"\"|\"(?:\\\\.|[^\"\\\\\\n])*\"|'(?:\\\\.|[^'\\\\\\n])*')"
                    + "|(?<keyword>\\b(?:as|assert|break|case|catch|class|continue|def|else|false|final|finally|for|"
                    + "if|import|in|instanceof|new|null|package|return|static|switch|throw|true|try|while)\\b)"
                    + "|(?<number>\\b\\d+(?:\\.\\d+)?(?:[eE][+-]?\\d+)?\\b)");
    private final PauseTransition highlight = new PauseTransition(Duration.millis(100));
    private ScriptLanguage language = ScriptLanguage.PYTHON;

    ScriptEditor() {
        getStyleClass().add("analysis-editor");
        setId("analysis-editor");
        setParagraphGraphicFactory(LineNumberFactory.get(this));
        setWrapText(false);
        highlight.setOnFinished(event -> highlight());
        textProperty().addListener((value, before, now) -> highlight.playFromStart());
        addEventFilter(KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() == KeyCode.TAB && !event.isShiftDown() && !event.isShortcutDown()) {
                replaceSelection("    ");
                event.consume();
            } else if (event.getCode() == KeyCode.ENTER && !event.isShortcutDown()) {
                var current = getParagraph(getCurrentParagraph()).getText();
                var preceding = current.substring(0, Math.min(getCaretColumn(), current.length()));
                var indent = preceding.substring(0, preceding.length() - preceding.stripLeading().length());
                if (preceding.stripTrailing().endsWith(language == ScriptLanguage.PYTHON ? ":" : "{"))
                    indent += "    ";
                replaceSelection("\n" + indent);
                event.consume();
            }
        });
    }

    ScriptLanguage language() { return language; }

    void setLanguage(ScriptLanguage language) {
        this.language = language;
        highlight();
    }

    void load(String source) {
        replaceText(source);
        getUndoManager().forgetHistory();
        moveTo(0);
        highlight();
    }

    @Override
    public void dispose() {
        highlight.stop();
        super.dispose();
    }

    private void highlight() {
        var text = getText();
        if (text.isEmpty() || text.length() > 250_000)
            return;
        var pattern = switch (language) {
            case PYTHON -> PYTHON;
            case R -> R;
            case GROOVY -> GROOVY;
        };
        var match = pattern.matcher(text);
        var styles = new StyleSpansBuilder<Collection<String>>();
        int offset = 0;
        while (match.find()) {
            String style = match.group("comment") != null ? "comment" : match.group("string") != null ? "string"
                    : match.group("keyword") != null ? "keyword" : "number";
            styles.add(List.of(), match.start() - offset);
            styles.add(List.of(style), match.end() - match.start());
            offset = match.end();
        }
        styles.add(List.of(), text.length() - offset);
        setStyleSpans(0, styles.create());
    }
}
