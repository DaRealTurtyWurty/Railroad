package dev.railroadide.railroad.ide.language.impl;

import dev.railroadide.railroad.ide.completion.JsonCompletionProvider;
import dev.railroadide.railroad.ide.language.BaseLanguageSupport;
import dev.railroadide.railroad.ide.language.EditorOpenView;
import dev.railroadide.railroad.ide.language.LanguageCapabilities;
import dev.railroadide.railroad.ide.sst.document.api.DocumentId;
import dev.railroadide.railroad.ide.sst.provider.api.*;
import dev.railroadide.railroad.ide.syntaxhighlighting.JsonSyntaxHighlighting;
import dev.railroadide.railroad.ide.ui.JsonCodeEditorPane;
import dev.railroadide.railroad.ide.ui.codeeditor.CodeEditorConfig;
import dev.railroadide.railroad.minecraft.json.FileSchema;
import dev.railroadide.railroad.plugin.spi.dto.Project;

import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;

/**
 * Provides JSON text editing with syntax highlighting, and completion in Minecraft files.
 */
public final class JsonLanguageSupport extends BaseLanguageSupport {
    /**
     * Creates language support for JSON source files.
     */
    public JsonLanguageSupport() {
        super("json", "JSON", Set.of("json"));
    }

    @Override
    public LanguageSession openSession(LanguageSessionContext context) {
        Project project = context.services().find(LanguageCapabilities.PROJECT).orElse(null);
        return new LanguageSession(CapabilityRegistry.builder()
            .add(LanguageCapabilities.HIGHLIGHTING, JsonSyntaxHighlighting::computeHighlighting)
            .add(SstCapabilities.COMPLETION, new JsonCompletionProvider(
                file -> project == null ? Optional.empty() : FileSchema.find(project, file)))
            .build());
    }

    @Override
    public EditorOpenView open(Project project, DocumentId documentId, Path file) {
        var editor = new JsonCodeEditorPane(
            project,
            documentId,
            file,
            CodeEditorConfig.fromLanguageSupport(project, file, this, JsonSyntaxHighlighting::computeHighlighting));
        return new EditorOpenView(
            editor,
            editor,
            languageId());
    }

    @Override
    public Set<CapabilityKey<?>> supportedCapabilities() {
        return Set.of(LanguageCapabilities.HIGHLIGHTING, SstCapabilities.COMPLETION);
    }
}
