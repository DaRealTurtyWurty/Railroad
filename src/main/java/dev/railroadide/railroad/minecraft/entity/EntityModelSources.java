package dev.railroadide.railroad.minecraft.entity;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import dev.railroadide.railroad.Railroad;
import dev.railroadide.railroad.ide.classparser.stub.ClassStub;
import dev.railroadide.railroad.ide.language.impl.index.JavaWorkspaceAnalysis;
import dev.railroadide.railroad.ide.sst.document.api.DocumentSnapshot;
import dev.railroadide.railroad.ide.sst.document.api.TextDocumentSnapshot;
import dev.railroadide.railroad.ide.sst.document.api.WorkspaceConfigurationSnapshot;
import dev.railroadide.railroad.ide.sst.document.api.WorkspaceSnapshot;
import dev.railroadide.railroad.ide.sst.impl.java.JavaSemanticAnalyzer;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceClasses;
import dev.railroadide.railroad.ide.sst.impl.java.eval.SourceUnit;
import dev.railroadide.railroad.ide.sst.project.ClassDecompiler;
import dev.railroadide.railroad.ide.sst.project.JavaLibrarySources;
import dev.railroadide.railroad.ide.sst.project.JavaProjectSemanticIndex.SymbolDescriptor;
import dev.railroadide.railroad.utility.FileUtils;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Finds the source of the classes that entity model code uses: the project's own files, including unsaved changes,
 * then source attached to a library, then a decompiled class. Library sources are kept, so Minecraft's classes are only
 * decompiled once per configured classpath.
 */
public final class EntityModelSources implements SourceClasses.Sources, AutoCloseable {
    private static final Cache<LibraryKey, Map<String, Optional<String>>> LIBRARIES = CacheBuilder.newBuilder()
        .maximumSize(2).build();

    private final JavaWorkspaceAnalysis analysis;
    private final WorkspaceSnapshot workspace;
    private final Runnable activityCheck;
    private final Map<String, SourceUnit> libraries;
    private @Nullable ClassDecompiler decompiler;

    /**
     * Creates sources for one run. The classpath is only opened while classes are looked up, and closed again by
     * {@link #close()}, so the build can still replace its files.
     *
     * @param analysis project analysis that the code is analyzed with
     * @param workspace open documents, whose text is newer than the files
     * @param activityCheck throws when the run is no longer wanted
     * @param libraries analyzed library files, kept by the caller between runs with the same analysis
     */
    public EntityModelSources(
        JavaWorkspaceAnalysis analysis,
        WorkspaceSnapshot workspace,
        Runnable activityCheck,
        Map<String, SourceUnit> libraries
    ) {
        this.analysis = analysis;
        this.workspace = workspace;
        this.activityCheck = activityCheck;
        this.libraries = libraries;
    }

    @Override
    public @Nullable SourceUnit find(String name) {
        for (String candidate = name;; candidate = candidate.substring(0, candidate.lastIndexOf('.'))) {
            for (SymbolDescriptor symbol : analysis.sourceIndex().lookupQualifiedName(candidate)) {
                if (symbol.isTopLevel())
                    return project(symbol.sourceFile());
            }

            ClassStub stub = analysis.lookupClassStub(candidate);
            if (stub != null) {
                String binary = stub.getFullName();
                int nested = binary.indexOf('$');
                return library(nested < 0 ? binary : binary.substring(0, nested));
            }

            if (candidate.lastIndexOf('.') < 0)
                return null;
        }
    }

    private @Nullable SourceUnit project(Path file) {
        String text = null;
        for (DocumentSnapshot document : workspace.documents().values()) {
            if (document instanceof TextDocumentSnapshot open
                && open.uri().filePath().map(FileUtils::normalizePath).filter(file::equals).isPresent()) {
                text = open.text().toString();
            }
        }

        try {
            if (text == null) {
                text = Files.readString(file);
            }
        } catch (IOException exception) {
            Railroad.LOGGER.warn("Failed to read {} for an entity model", file, exception);
            return null;
        }

        return new SourceUnit(file, text, JavaSemanticAnalyzer.analyzeFacts(text, analysis, activityCheck), true);
    }

    private @Nullable SourceUnit library(String binaryName) {
        if (libraries.containsKey(binaryName))
            return libraries.get(binaryName);

        Map<String, Optional<String>> texts;
        try {
            var key = new LibraryKey(workspace.configuration(), analysis.classpath());
            texts = LIBRARIES.get(key, ConcurrentHashMap::new);
        } catch (ExecutionException exception) {
            throw new IllegalStateException(exception);
        }

        Optional<String> text = texts.get(binaryName);
        if (text == null) {
            text = read(binaryName);
            texts.put(binaryName, text);
        }

        SourceUnit unit = text.map(source -> new SourceUnit(null, source,
            JavaSemanticAnalyzer.analyzeFacts(source, analysis, activityCheck), false)).orElse(null);
        libraries.put(binaryName, unit);
        return unit;
    }

    private Optional<String> read(String binaryName) {
        try {
            if (decompiler == null) {
                decompiler = new ClassDecompiler(analysis.classpath());
            }

            Optional<String> attached = attached(decompiler, binaryName);
            return attached.isPresent() ? attached : decompiler.decompile(binaryName);
        } catch (IOException | UncheckedIOException exception) {
            Railroad.LOGGER.warn("Failed to read the class {} for an entity model", binaryName, exception);
            return Optional.empty();
        }
    }

    private static Optional<String> attached(ClassDecompiler decompiler, String binaryName) throws IOException {
        Path archive = decompiler.archive(binaryName).orElse(null);
        if (archive == null)
            return Optional.empty();

        String entry = binaryName.replace('.', '/') + ".java";
        for (Path sources : JavaLibrarySources.sourceArchives(archive)) {
            try (var zip = new ZipFile(sources.toFile())) {
                ZipEntry found = zip.getEntry(entry);
                if (found != null) {
                    try (InputStream input = zip.getInputStream(found)) {
                        return Optional.of(new String(input.readAllBytes(), StandardCharsets.UTF_8));
                    }
                }
            }
        }

        return Optional.empty();
    }

    /**
     * Closes the classpath until a class is looked up again.
     */
    @Override
    public void close() {
        if (decompiler == null)
            return;

        try {
            decompiler.close();
        } catch (IOException exception) {
            Railroad.LOGGER.warn("Failed to close the classpath of entity models", exception);
        }

        decompiler = null;
    }

    private record LibraryKey(WorkspaceConfigurationSnapshot configuration, List<Path> classpath) {
    }
}
