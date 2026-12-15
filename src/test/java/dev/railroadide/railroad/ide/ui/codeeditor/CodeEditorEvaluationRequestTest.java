package dev.railroadide.railroad.ide.ui.codeeditor;

import dev.railroadide.railroad.ide.language.LanguageSupportRegistry;
import dev.railroadide.railroad.ide.language.LanguageSupports;
import dev.railroadide.railroad.ide.language.impl.JavaLanguageSupport;
import dev.railroadide.railroad.ide.sst.document.api.*;
import dev.railroadide.railroad.ide.sst.provider.api.EvaluationProvider;
import dev.railroadide.railroad.ide.sst.provider.api.EvaluationResult;
import dev.railroadide.railroad.ide.sst.request.api.*;
import dev.railroadide.railroad.localization.L18n;
import dev.railroadide.railroad.localization.Languages;
import dev.railroadide.railroad.plugin.spi.dto.Project;
import dev.railroadide.railroad.project.RailroadProject;
import dev.railroadide.railroad.settings.keybinds.Keybinds;
import javafx.application.Platform;
import javafx.scene.control.MenuItem;
import javafx.scene.image.WritableImage;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static dev.railroadide.railroad.ide.ui.codeeditor.CodeEditorRequestTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

public class CodeEditorEvaluationRequestTest {
    private static final String EXPRESSION = "Costs.energy(3)";
    private static final String SOURCE = "class Machine { int energy = " + EXPRESSION + "; }";
    private static final int START = SOURCE.indexOf(EXPRESSION);
    private static final int END = START + EXPRESSION.length();
    private static final String HELPER = """
        final class Costs {
            static final int BASE = 10;
            static int energy(int tier) {
                int total = 0;
                for (int i = 1; i <= tier; i++) {
                    total += BASE * i;
                }
                return total;
            }
        }
        """;

    @TempDir
    public Path directory;
    private Project project;
    private TextDocumentSnapshot helper;

    @BeforeAll
    public static void initializeFx() throws Exception {
        startFx();
        onFx(() -> {
            Platform.setImplicitExit(false);
            L18n.loadLanguage(Languages.EN_US);
            Keybinds.initialize();
            return null;
        });
    }

    @BeforeEach
    public void setUp() throws Exception {
        project = onFx(() -> new RailroadProject(directory, "Evaluation", new WritableImage(1, 1)));
        Path costs = Files.writeString(directory.resolve("Costs.java"), HELPER);
        helper = new TextDocumentSnapshot(DocumentId.create(), DocumentUri.fromPath(costs), DocumentVersion.initial(),
            "java", HELPER, StandardCharsets.UTF_8);
    }

    @Test
    public void displaysDetachedPreviewsAndVoidWithoutStringQuoting() throws Exception {
        try (Fixture fixture = open((context, _) -> new FeatureResult<>(context,
            new EvaluationResult.Value("int[]", new EvaluationResult.Preview("[1, 2]"))))) {
            assertEquals("int[] [1, 2]", fixture.evaluate());
        }

        try (Fixture fixture = open(
            (context, _) -> new FeatureResult<>(context, new EvaluationResult.Value("void", null)))) {
            assertEquals("void", fixture.evaluate());
        }
    }

    @Test
    public void editorActionUsesTheJavaSessionAndUnsavedHelper() throws Exception {
        LanguageSupports.initialize();
        var support = LanguageSupportRegistry.getExpected(JavaLanguageSupport.LANGUAGE_ID);
        try {
            var config = CodeEditorConfig.fromLanguageSupport(project, directory.resolve("Machine.java"), support,
                null);
            assertNotNull(config.evaluationProvider());
            try (Fixture fixture = open(config.evaluationProvider())) {
                assertEquals("int 60", fixture.evaluate());
                fixture.store.publishOverlay(editedHelper(HELPER.replace("10", "12")));
                assertNull(fixture.message());
                assertEquals("int 72", fixture.evaluate());
                var loop = new TextDocumentSnapshot(helper.id(), helper.uri(),
                    helper.version().next().next(), "java",
                    "class Costs { static int energy(int tier) { while (true) {} } }", StandardCharsets.UTF_8);
                fixture.store.publishOverlay(loop);
                String stopped = fixture.evaluate();
                assertTrue(stopped.contains("Evaluation limit reached"), stopped);
                assertTrue(stopped.contains("Costs.java"), stopped);
                fixture.store.publishOverlay(new TextDocumentSnapshot(helper.id(), helper.uri(), loop.version().next(),
                    "java", HELPER, StandardCharsets.UTF_8));
                assertEquals("int 60", fixture.evaluate());
                assertEquals(HELPER, Files.readString(directory.resolve("Costs.java")));
                onFx(() -> {
                    assertEquals(SOURCE, fixture.editor.getText());
                    assertEquals(EXPRESSION, fixture.editor.getSelectedText());
                    return null;
                });
            }
        } finally {
            LanguageSupportRegistry.runtime().closeProject(project);
        }
    }

    @Test
    public void unavailableLanguagesOmitTheAction() throws Exception {
        try (Fixture fixture = open(null)) {
            onFx(() -> {
                assertFalse(fixture.editor.canEvaluateSelection());
                assertTrue(fixture.menuItem().isEmpty());
                return null;
            });
        }
    }

    @Test
    public void typingAndSelectionArePassiveAndOnlyTheExplicitActionCallsTheProvider() throws Exception {
        var calls = new AtomicInteger();
        try (Fixture fixture = open((context, range) -> {
            calls.incrementAndGet();
            assertFalse(Platform.isFxApplicationThread());
            assertEquals(new TextRange(START, END), range);
            assertTrue(((TextDocumentSnapshot) context.documentSnapshot()).text().endsWith("// edit"));
            return new FeatureResult<>(context, new EvaluationResult.Value("String", ""));
        })) {
            onFx(() -> {
                fixture.editor.appendText(" // edit");
                assertTrue(fixture.menuItem().orElseThrow().isDisable());
                fixture.editor.evaluateSelection();
                fixture.editor.selectRange(END, START);
                return null;
            });

            assertNull(fixture.message());
            assertEquals(0, calls.get());
            assertEquals("String \"\"", fixture.evaluate());
            assertEquals(1, calls.get());
        }
    }

    @Test
    public void displaysHelperExceptionWithOneBasedSourcePosition() throws Exception {
        int start = HELPER.indexOf("BASE * i");
        var location = Location.TextLocation.from(helper, start, start + 8);
        try (Fixture fixture = open((context, range) -> new FeatureResult<>(context,
            new EvaluationResult.Failure(EvaluationResult.Kind.THROWN, "ArithmeticException", location)))) {
            String message = fixture.evaluate();
            assertTrue(message.contains("ArithmeticException"));
            assertTrue(message.contains("Costs.java:6:22"), message);
        }
    }

    @Test
    public void rejectsForeignResultsAndRecoversAfterTimeout() throws Exception {
        var calls = new AtomicInteger();
        try (Fixture fixture = open((context, range) -> switch (calls.incrementAndGet()) {
            case 1 -> new FeatureResult<>(new FeatureRequestContext(context.workspaceSnapshot(),
                context.documentSnapshot(), context.cancellationToken(), context.deadline()),
                new EvaluationResult.Value("int", 123));
            case 2 -> throw new DeadlineExceededException();

            case 3 -> new FeatureResult<>(context, new EvaluationResult.Value("String", null));
            default -> new FeatureResult<>(context, new EvaluationResult.Value("null", null));
        })) {
            assertNull(fixture.evaluate());
            assertEquals("Evaluation timed out", fixture.evaluate());
            assertEquals("String null", fixture.evaluate());
            assertEquals("null", fixture.evaluate());
        }
    }

    @TestFactory
    public Stream<DynamicTest> lifecycleChangesDiscardAlreadyQueuedResults() {
        return Stream.of("selection", "edit", "helper", "rename", "classpath", "store", "project", "close", "unload",
            "escape")
            .map(change -> DynamicTest.dynamicTest(change, () -> discardQueuedResult(change)));
    }

    private void discardQueuedResult(String change) throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (Fixture fixture = open((context, range) -> {
            started.countDown();
            await(release);
            return new FeatureResult<>(context, new EvaluationResult.Value("int", 60));
        })) {
            fixture.request();
            await(started);
            var observed = new CompletableFuture<String>();
            try (FxBlocker blocker = FxBlocker.start(() -> {
                CodeEditorPane editor = fixture.editor;
                switch (change) {
                    case "selection" -> {
                        editor.selectRange(START + 1, END);
                        editor.selectRange(START, END);
                    }

                    case "edit" -> {
                        editor.appendText(" ");
                        editor.selectRange(START, END);
                    }

                    case "helper" -> fixture.store.publishOverlay(editedHelper(HELPER.replace("10", "12")));
                    case "rename" -> fixture.store.relocate(helper.id(),
                        DocumentUri.fromPath(directory.resolve("Renamed.java")));
                    case "classpath" -> fixture.store.publishConfiguration(
                        new WorkspaceConfigurationSnapshot(1, Set.of("app"), Map.of("module.app.classpath", "new")));
                    case "store", "project" -> {
                        WorkspaceSnapshot old = fixture.store.capture();
                        var replacement = new DefaultDocumentStore(change.equals("project") ? "new" : old.projectId(),
                            old.configuration());
                        old.documents().values().forEach(replacement::publishBacking);
                        editor.setDocumentStore(replacement);
                    }

                    case "close" -> editor.close();
                    case "unload" -> fixture.lifetime.cancel();
                    case "escape" -> editor.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ESCAPE,
                        false, false, false, false));
                    default -> throw new AssertionError(change);
                }
            })) {
                release.countDown();
                awaitRequests(fixture.editor.featureRequests);
                // Observe immediately after publication, before any deferred workspace refresh can hide a stale result.
                Platform.runLater(() -> observed.complete(fixture.editor.navigationMessage()));
                blocker.releaseAndAwait();
            }

            assertNull(observed.get(10, TimeUnit.SECONDS));
        } finally {
            release.countDown();
        }
    }

    @Test
    public void repeatedEvaluationCancelsTheOldRequestAndIgnoresLateCompletion() throws Exception {
        var first = new CompletableFuture<FeatureRequestContext>();
        var release = new CompletableFuture<Void>();
        var finished = new CountDownLatch(1);
        try (Fixture fixture = open((context, range) -> {
            if (first.complete(context)) {
                release.join();
                finished.countDown();
                return new FeatureResult<>(context, new EvaluationResult.Value("int", 60));
            }

            return new FeatureResult<>(context, new EvaluationResult.Value("int", 72));
        })) {
            fixture.request();
            FeatureRequestContext old = first.get(10, TimeUnit.SECONDS);
            assertEquals("int 72", fixture.evaluate());
            assertTrue(old.cancellationToken().isCancellationRequested());
            release.complete(null);
            await(finished);
            assertEquals("int 72", fixture.message());
        } finally {
            release.complete(null);
        }
    }

    private TextDocumentSnapshot editedHelper(String text) {
        return new TextDocumentSnapshot(helper.id(), helper.uri(), helper.version().next(), "java", text,
            StandardCharsets.UTF_8);
    }

    private Fixture open(@Nullable EvaluationProvider provider) throws Exception {
        Path file = Files.writeString(directory.resolve("Machine.java"), SOURCE);
        var store = new DefaultDocumentStore(directory.toString(), new WorkspaceConfigurationSnapshot(0, Set.of("app"),
            Map.of("module.app.sources", directory + ":generated=false")));
        store.publishBacking(helper);
        var lifetime = new CancellationTokenSource();
        return onFx(() -> {
            var config = new CodeEditorConfig("java", null, null, null, null, null, null, null, provider, null,
                null, lifetime.token());
            var editor = new CodeEditorPane(project, DocumentId.create(), file, config);
            store.publishBacking(editor.captureSnapshot());
            editor.setDocumentStore(store);
            editor.selectRange(START, END);
            return new Fixture(editor, store, lifetime);
        });
    }

    private record Fixture(CodeEditorPane editor, DefaultDocumentStore store, CancellationTokenSource lifetime)
        implements AutoCloseable {
        private Optional<MenuItem> menuItem() {
            return editor.createEditorContextMenu().getItems().stream()
                .filter(item -> "railroad:evaluate_selection".equals(item.getProperties().get("railroad:command-id")))
                .findFirst();
        }

        private void request() throws Exception {
            onFx(() -> {
                MenuItem item = menuItem().orElseThrow();
                assertEquals("Evaluate Selection", item.getText());
                assertFalse(item.isDisable());
                item.fire();
                return null;
            });
        }

        private String evaluate() throws Exception {
            request();
            return message();
        }

        private String message() throws Exception {
            awaitRequests(editor.featureRequests);
            return onFx(editor::navigationMessage);
        }

        @Override
        public void close() throws Exception {
            onFx(() -> {
                editor.discardChangesOnClose();
                editor.close();
                editor.dispose();
                return null;
            });

            awaitRequests(editor.featureRequests);
        }
    }
}
