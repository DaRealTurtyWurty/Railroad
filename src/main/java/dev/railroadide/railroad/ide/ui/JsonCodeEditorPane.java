package dev.railroadide.railroad.ide.ui;

import dev.railroadide.railroad.ide.sst.document.api.DocumentId;
import dev.railroadide.railroad.ide.ui.codeeditor.CodeEditorConfig;
import dev.railroadide.railroad.ide.ui.codeeditor.CodeEditorPane;
import dev.railroadide.railroad.minecraft.json.SchemaService;
import dev.railroadide.railroad.plugin.spi.dto.Project;
import dev.railroadide.railroad.settings.Settings;
import dev.railroadide.railroad.settings.handler.SettingsHandler;
import javafx.application.Platform;
import javafx.scene.control.IndexRange;
import javafx.scene.input.KeyEvent;

import java.nio.file.Path;

/**
 * Adds automatic bracket and quote pairs and JSON indentation to the code editor.
 */
public class JsonCodeEditorPane extends CodeEditorPane {
    /**
     * Language identifier used for JSON documents.
     */
    public static final String LANGUAGE_ID = "json";

    private final SchemaService schemas;
    private final Runnable schemaListener = () -> Platform.runLater(this::refreshDiagnostics);

    /**
     * Creates a JSON editor.
     *
     * @param project project whose files and workspace are being displayed
     * @param documentId authoritative logical identity shared with the editor tab
     * @param item file to open in the editor
     * @param config language-service configuration for the editor
     * @param schemas source of the schemas, whose updates make the editor check its document again until it is closed
     */
    public JsonCodeEditorPane(
        Project project,
        DocumentId documentId,
        Path item,
        CodeEditorConfig config,
        SchemaService schemas
    ) {
        super(project, documentId, item, config);
        this.schemas = schemas;
        schemas.addListener(schemaListener);
        autoInsertPairs();
    }

    @Override
    public void close() {
        super.close();
        if (isEditorClosed()) {
            schemas.removeListener(schemaListener);
        }
    }

    private void autoInsertPairs() {
        addEventFilter(KeyEvent.KEY_TYPED, event -> {
            if (event.isConsumed() || !isEditable())
                return;

            String ch = event.getCharacter();
            if (ch == null || ch.isEmpty())
                return;

            String closing = switch (ch) {
                case "[" -> "]";
                case "{" -> "}";
                case "\"" -> "\"";
                case "(" -> ")";
                case "'" -> "'";
                case "<" -> ">";
                case "`" -> "`";
                default -> null;
            };

            if (closing != null) {
                int pos = getCaretPosition();
                boolean insideString = isInsideString(pos);
                boolean allowInside = SettingsHandler.getValue(Settings.AUTO_PAIR_INSIDE_STRINGS);

                if (!insideString || allowInside) {
                    replaceText(pos, pos, ch + closing);
                    moveTo(pos + 1);
                    event.consume();
                }
            }
        });
    }

    private boolean isInsideString(int position) {
        String text = getText().substring(0, position);
        boolean inString = false;
        boolean escaped = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (escaped) {
                escaped = false;
            } else if (c == '\\') {
                escaped = true;
            } else if (c == '"') {
                inString = !inString;
            }
        }

        return inString;
    }

    @Override
    protected void insertNewline(IndexRange selection, String indentation) {
        int start = selection.getStart();
        int end = selection.getEnd();
        char previous = start > 0 ? getText(start - 1, start).charAt(0) : '\0';
        char next = end < getLength() ? getText(end, end + 1).charAt(0) : '\0';
        String bracketIndentation = "    ";
        if ((previous == '{' && next == '}') || (previous == '[' && next == ']')) {
            splitBracketPair(selection, indentation, indentation + bracketIndentation);
        } else if (previous == '{' || previous == '[') {
            super.insertNewline(selection, indentation + bracketIndentation);
        } else if ((next == '}' || next == ']') && indentation.length() >= bracketIndentation.length()) {
            super.insertNewline(selection,
                indentation.substring(0, indentation.length() - bracketIndentation.length()));
        } else {
            super.insertNewline(selection, indentation);
        }
    }

    @Override
    protected boolean shouldRequestSignatureHelp(String text, int caret, boolean textChanged) {
        return false;
    }
}
