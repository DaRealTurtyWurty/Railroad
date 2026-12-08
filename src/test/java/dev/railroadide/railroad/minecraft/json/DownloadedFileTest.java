package dev.railroadide.railroad.minecraft.json;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.railroadide.railroad.ide.WorkspaceModes;
import okhttp3.OkHttpClient;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

public class DownloadedFileTest {
    @TempDir
    private Path directory;
    private Path folder;
    private HttpServer server;
    private OkHttpClient client;
    private DownloadedFile<MinecraftSchemas> file;

    private volatile int status = 200;
    private volatile String body = schemas("First");
    private volatile @Nullable String etag = "W/\"1\"";
    private volatile @Nullable String requestedEtag;
    private volatile @Nullable String userAgent;

    @BeforeAll
    public static void registerWorkspaceModes() {
        WorkspaceModes.initialize();
    }

    @BeforeEach
    public void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/symbols", this::respond);
        server.start();

        folder = directory.resolve("minecraft/schemas");
        client = new OkHttpClient();
        file = new DownloadedFile<>(client,
            "http://" + server.getAddress().getAddress().getHostAddress() + ":" + server.getAddress().getPort()
                + "/symbols",
            folder, "symbols", SchemaLoader::load);
    }

    @AfterEach
    public void stopServer() {
        client.dispatcher().executorService().shutdown();
        client.connectionPool().evictAll();
        server.stop(0);
    }

    @Test
    public void readsNothingBeforeTheFirstDownload() throws IOException {
        assertEquals(Optional.empty(), file.read());
    }

    @Test
    public void keepsWhatItDownloads() throws IOException {
        assertEquals(Set.of("First"), types(file.download()));
        assertEquals(Set.of("First"), types(file.read()));
        assertNull(requestedEtag);
        assertTrue(String.valueOf(userAgent).contains("Railroad"), userAgent);
        assertEquals(Set.of("symbols.json", "symbols.etag"), files());
    }

    @Test
    public void downloadsAgainOnlyAfterAChange() throws IOException {
        file.download();

        assertEquals(Optional.empty(), file.download());
        assertEquals("W/\"1\"", requestedEtag);
        assertEquals(Set.of("First"), types(file.read()));

        body = schemas("Second");
        etag = "W/\"2\"";
        assertEquals(Set.of("Second"), types(file.download()));
        assertEquals(Set.of("Second"), types(file.read()));
        assertEquals(Optional.empty(), file.download());
        assertEquals("W/\"2\"", requestedEtag);
    }

    @Test
    public void keepsTheOldSchemasWhenTheNewOnesCannotBeRead() throws IOException {
        file.download();
        etag = "W/\"2\"";

        for (String unreadable : new String[]{"", "[]", "{}", "{\"mcdoc\": ", "{\"mcdoc\": {\"First\": {}}}"}) {
            body = unreadable;
            assertThrows(IOException.class, file::download, unreadable);
            assertEquals("W/\"1\"", requestedEtag, unreadable);
            assertEquals(Set.of("First"), types(file.read()), unreadable);
            assertEquals(Set.of("symbols.json", "symbols.etag"), files(), unreadable);
        }
    }

    @Test
    public void keepsTheOldSchemasWhenTheServerFails() throws IOException {
        file.download();
        etag = "W/\"2\"";
        status = 503;

        assertThrows(IOException.class, file::download);
        assertEquals(Set.of("First"), types(file.read()));

        server.stop(0);
        client.connectionPool().evictAll();
        assertThrows(IOException.class, file::download);
        assertEquals(Set.of("First"), types(file.read()));
    }

    @Test
    public void replacesADamagedFile() throws IOException {
        file.download();
        Files.writeString(folder.resolve("symbols.json"), "{\"mcdoc\": ");

        assertThrows(IOException.class, file::read);
        assertEquals(Set.of("First"), types(file.download()));
        assertNull(requestedEtag);
        assertEquals(Set.of("First"), types(file.read()));
    }

    @Test
    public void replacesADeletedFile() throws IOException {
        file.download();
        Files.delete(folder.resolve("symbols.json"));

        assertEquals(Set.of("First"), types(file.download()));
        assertNull(requestedEtag);
    }

    @Test
    public void forgetsTheEtagOfOlderSchemas() throws IOException {
        file.download();
        body = schemas("Second");
        etag = null;

        assertEquals(Set.of("Second"), types(file.download()));
        assertEquals(Set.of("Second"), types(file.download()));
        assertNull(requestedEtag);
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            requestedEtag = exchange.getRequestHeaders().getFirst("If-None-Match");
            userAgent = exchange.getRequestHeaders().getFirst("User-Agent");
            if (etag != null) {
                exchange.getResponseHeaders().set("ETag", etag);
                if (etag.equals(requestedEtag)) {
                    exchange.sendResponseHeaders(304, -1);
                    return;
                }
            }

            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private Set<String> files() throws IOException {
        try (Stream<Path> files = Files.list(folder)) {
            return files.map(file -> file.getFileName().toString()).collect(Collectors.toSet());
        }
    }

    private static Set<String> types(Optional<MinecraftSchemas> schemas) {
        return schemas.orElseThrow().types().keySet();
    }

    private static String schemas(String type) {
        return "{\"mcdoc\": {\"" + type + "\": {\"kind\": \"boolean\"}}, \"mcdoc/dispatcher\": {}}";
    }
}
