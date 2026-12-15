package dev.railroadide.railroad.ide.language.impl;

import dev.railroadide.railroad.ide.completion.JavaCompletionProvider;
import dev.railroadide.railroad.ide.diagnostics.JavaDiagnosticsProvider;
import dev.railroadide.railroad.ide.language.BaseLanguageSupport;
import dev.railroadide.railroad.ide.language.EditorOpenView;
import dev.railroadide.railroad.ide.language.LanguageCapabilities;
import dev.railroadide.railroad.ide.language.impl.index.JavaAnalysisContextProvider;
import dev.railroadide.railroad.ide.language.impl.index.JavaWorkspaceAnalysis;
import dev.railroadide.railroad.ide.sst.project.JavaLibrarySources;
import dev.railroadide.railroad.ide.language.impl.index.JavaLanguageIndexContextContributor;
import dev.railroadide.railroad.ide.language.impl.index.JavaProjectLanguageIndexer;
import dev.railroadide.railroad.ide.language.index.ProjectLanguageIndexService.Session;
import dev.railroadide.railroad.ide.language.index.WorkspaceConfigurationParticipant;
import dev.railroadide.railroad.ide.language.jvm.JvmDeclarationProvider;
import dev.railroadide.railroad.ide.sst.document.api.WorkspaceConfigurationSnapshot;
import dev.railroadide.railroad.ide.signature.JavaSignatureHelpProvider;
import dev.railroadide.railroad.ide.sst.document.api.DocumentId;
import dev.railroadide.railroad.ide.sst.impl.java.JavaEvaluationProvider;
import dev.railroadide.railroad.ide.sst.impl.java.JavaSstServices;
import dev.railroadide.railroad.ide.sst.impl.java.JavaSyntaxParser;
import dev.railroadide.railroad.ide.sst.project.JavaProjectSemanticPersistence;
import dev.railroadide.railroad.ide.sst.provider.api.*;
import dev.railroadide.railroad.ide.sst.request.api.FeatureResult;
import dev.railroadide.railroad.ide.sst.request.api.RequestContext;
import dev.railroadide.railroad.ide.syntaxhighlighting.TreeSitterJavaSyntaxHighlighting;
import dev.railroadide.railroad.ide.ui.EntityModelPane;
import dev.railroadide.railroad.ide.ui.JavaEditorFeatures;
import dev.railroadide.railroad.ide.ui.codeeditor.CodeEditorPane;
import dev.railroadide.railroad.ide.ui.codeeditor.CodeEditorConfig;
import dev.railroadide.railroad.plugin.spi.dto.Project;
import dev.railroadide.railroad.utility.ShutdownHooks;
import javafx.beans.property.SimpleObjectProperty;

import java.nio.file.Path;
import java.util.function.Function;
import java.util.Set;

/**
 * Integrates Java editing, diagnostics, completion, signature help, and semantic project indexes.
 */
public final class JavaLanguageSupport extends BaseLanguageSupport {
    /**
     * Stable identifier for Java language features and indexes.
     */
    public static final String LANGUAGE_ID = "java";
    private static final JavaAnalysisContextProvider ANALYSIS_CONTEXT_PROVIDER = new JavaAnalysisContextProvider();

    static {
        ShutdownHooks.addHook(ANALYSIS_CONTEXT_PROVIDER::close);
    }

    /**
     * Creates support for Java source files with the standard Java language identifier.
     */
    public JavaLanguageSupport() {
        super(LANGUAGE_ID, "Java", Set.of("java"));
    }

    @Override
    public EditorOpenView open(Project project, DocumentId documentId, Path file) {
        var config = CodeEditorConfig.fromLanguageSupport(project, file, this,
            TreeSitterJavaSyntaxHighlighting::computeHighlighting);
        var editorPane = new CodeEditorPane(project, documentId, file, config);
        var pane = new EntityModelPane(editorPane, analysis(project), config.providerLifetime());
        return new EditorOpenView(pane, new SimpleObjectProperty<>(editorPane), editorPane.textEditorAccess(),
            languageId(), pane::attach, pane::rebind, pane::close);
    }

    @Override
    public Set<CapabilityKey<?>> supportedCapabilities() {
        return Set.of(SstCapabilities.PARSING, SstCapabilities.SEMANTICS, SstCapabilities.INDEX_EXTRACTION,
            SstCapabilities.INDEX_QUERY, SstCapabilities.DIAGNOSTICS, SstCapabilities.EVALUATION,
            SstCapabilities.COMPLETION, SstCapabilities.SIGNATURE_HELP, LanguageCapabilities.INDEXER,
            LanguageCapabilities.PERSISTENCE, LanguageCapabilities.INDEX_CONTEXT, LanguageCapabilities.INDEX_WARMUP,
            LanguageCapabilities.WORKSPACE_CONFIGURATION,
            LanguageCapabilities.HIGHLIGHTING, LanguageCapabilities.EDITOR_FEATURES, SstCapabilities.NAVIGATION,
            SstCapabilities.RENAME,
            SstCapabilities.CODE_ACTIONS);
    }

    private static Function<RequestContext, JavaWorkspaceAnalysis> analysis(Project project) {
        return request -> ANALYSIS_CONTEXT_PROVIDER.index(request, () -> JvmDeclarationProvider.of(project));
    }

    @Override
    public LanguageSession openSession(LanguageSessionContext context) {
        Project project = context.services().find(LanguageCapabilities.PROJECT).orElseThrow();
        var semantics = new JavaSstServices(JavaLibrarySources.shared(), analysis(project));
        return new LanguageSession(CapabilityRegistry.builder()
            .add(LanguageCapabilities.HIGHLIGHTING, TreeSitterJavaSyntaxHighlighting::computeHighlighting)
            .add(LanguageCapabilities.EDITOR_FEATURES, new JavaEditorFeatures())
            .add(SstCapabilities.DIAGNOSTICS, new JavaDiagnosticsProvider(project, null, semantics::capture))
            .add(SstCapabilities.COMPLETION, new JavaCompletionProvider(project, null, semantics::capture))
            .add(SstCapabilities.SIGNATURE_HELP, new JavaSignatureHelpProvider(semantics::capture))
            .add(SstCapabilities.PARSING, request -> new FeatureResult<>(request, JavaSyntaxParser.parse(request)))
            .add(SstCapabilities.SEMANTICS, semantics)
            .add(SstCapabilities.EVALUATION, new JavaEvaluationProvider(semantics::capture))
            .add(SstCapabilities.INDEX_EXTRACTION, semantics)
            .add(SstCapabilities.INDEX_QUERY, semantics)
            .add(LanguageCapabilities.INDEXER, new JavaProjectLanguageIndexer())
            .add(LanguageCapabilities.PERSISTENCE, new JavaProjectSemanticPersistence())
            .add(LanguageCapabilities.INDEX_CONTEXT, new JavaLanguageIndexContextContributor())
            .add(LanguageCapabilities.INDEX_WARMUP, ANALYSIS_CONTEXT_PROVIDER::index)
            .add(LanguageCapabilities.WORKSPACE_CONFIGURATION, new JavaWorkspaceConfigurationParticipant())
            .add(SstCapabilities.NAVIGATION, semantics)
            .add(SstCapabilities.RENAME, semantics)
            .add(SstCapabilities.CODE_ACTIONS, semantics)
            .build());
    }

    private static final class JavaWorkspaceConfigurationParticipant implements WorkspaceConfigurationParticipant {
        @Override
        public WorkspaceConfigurationSnapshot prepare(Session session, WorkspaceConfigurationSnapshot configuration) {
            return ANALYSIS_CONTEXT_PROVIDER.prepareConfiguration(session, configuration);
        }

        @Override
        public void adopt(Session session, WorkspaceConfigurationSnapshot configuration) {
            ANALYSIS_CONTEXT_PROVIDER.adoptConfiguration(session, configuration);
        }

        @Override
        public void release(Session session) {
            ANALYSIS_CONTEXT_PROVIDER.closeSession(session);
        }
    }

    /**
     * Returns the shared provider combining Java project, library, and JDK indexes.
     *
     * @return the shared analysis context provider
     */
    public static JavaAnalysisContextProvider analysisContextProvider() {
        return ANALYSIS_CONTEXT_PROVIDER;
    }
}
