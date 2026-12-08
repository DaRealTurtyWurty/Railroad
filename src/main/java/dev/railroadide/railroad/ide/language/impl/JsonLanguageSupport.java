package dev.railroadide.railroad.ide.language.impl;

import dev.railroadide.railroad.Services;
import dev.railroadide.railroad.ide.completion.JsonCompletionProvider;
import dev.railroadide.railroad.ide.diagnostics.JsonDiagnosticsProvider;
import dev.railroadide.railroad.ide.hover.JsonHoverProvider;
import dev.railroadide.railroad.ide.language.BaseLanguageSupport;
import dev.railroadide.railroad.ide.language.EditorOpenView;
import dev.railroadide.railroad.ide.language.LanguageCapabilities;
import dev.railroadide.railroad.ide.sst.document.api.DocumentId;
import dev.railroadide.railroad.ide.sst.provider.api.*;
import dev.railroadide.railroad.ide.syntaxhighlighting.JsonSyntaxHighlighting;
import dev.railroadide.railroad.ide.ui.JsonCodeEditorPane;
import dev.railroadide.railroad.ide.ui.JsonResourcePane;
import dev.railroadide.railroad.ide.ui.codeeditor.CodeEditorConfig;
import dev.railroadide.railroad.minecraft.json.FileSchema;
import dev.railroadide.railroad.plugin.spi.dto.Project;
import javafx.beans.property.SimpleObjectProperty;

import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

/**
 * Provides JSON text editing with syntax highlighting and errors, and completion, warnings and
 * descriptions in Minecraft files.
 */
public final class JsonLanguageSupport extends BaseLanguageSupport {
    /**
     * Creates language support for JSON source files.
     */
    public JsonLanguageSupport() {
        super("json", "JSON", Set.of("json"));
    }

    @Override
    public EditorOpenView open(Project project, DocumentId documentId, Path file) {
        var editor = new JsonCodeEditorPane(
            project,
            documentId,
            file,
            CodeEditorConfig.fromLanguageSupport(project, file, this, JsonSyntaxHighlighting::computeHighlighting),
            Services.MINECRAFT_SCHEMAS);
        var pane = new JsonResourcePane(project, editor, Services.MINECRAFT_SCHEMAS);
        return new EditorOpenView(pane, new SimpleObjectProperty<>(editor), editor.textEditorAccess(), languageId(),
            _ -> {
            }, pane::rebind, pane::close);
    }

    @Override
    public LanguageSession openSession(LanguageSessionContext context) {
        Project project = context.services().find(LanguageCapabilities.PROJECT).orElse(null);
        Function<Path, Optional<FileSchema>> schemas = file -> project == null
            ? Optional.empty()
            : FileSchema.find(project, file);
        return new LanguageSession(CapabilityRegistry.builder()
            .add(LanguageCapabilities.HIGHLIGHTING, JsonSyntaxHighlighting::computeHighlighting)
            .add(SstCapabilities.COMPLETION, new JsonCompletionProvider(schemas))
            .add(SstCapabilities.DIAGNOSTICS, new JsonDiagnosticsProvider(schemas))
            .add(SstCapabilities.HOVER, new JsonHoverProvider(schemas))
            .build());
    }

    @Override
    public Set<CapabilityKey<?>> supportedCapabilities() {
        return Set.of(LanguageCapabilities.HIGHLIGHTING, SstCapabilities.COMPLETION, SstCapabilities.DIAGNOSTICS,
            SstCapabilities.HOVER);
    }
}
