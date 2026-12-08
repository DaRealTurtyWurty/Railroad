package dev.railroadide.railroad.minecraft.json;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.railroadide.railroad.ide.WorkspaceModes;
import okhttp3.OkHttpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
public class SchemaServiceTest {
    @TempDir
    private Path folder;
    private HttpServer server;
    private OkHttpClient client;
    private SchemaService service;

    private final AtomicInteger requests = new AtomicInteger();
    private final Semaphore finishedUpdates = new Semaphore(0);
    private volatile CountDownLatch mayRespond = new CountDownLatch(0);
    private volatile int status = 200;
    private volatile String type = "First";
    private volatile Instant now = Instant.parse("2026-01-01T00:00:00Z");

    @BeforeAll
    public static void registerWorkspaceModes() {
        WorkspaceModes.initialize();
    }

    @BeforeEach
    public void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/vanilla-mcdoc/symbols", this::respond);
        server.createContext("/mcje/versions/26.1/registries", this::respondWithRegistries);
        server.start();

        client = new OkHttpClient();
        String url = "http://" + server.getAddress().getAddress().getHostAddress() + ":"
            + server.getAddress().getPort();
        service = new SchemaService(client, url, folder, this::time);
    }

    @AfterEach
    public void stopServer() {
        mayRespond.countDown();
        client.dispatcher().executorService().shutdown();
        client.connectionPool().evictAll();
        server.stop(0);
    }

    @Test
    public void startsOneUpdateWithoutWaitingForIt() throws InterruptedException {
        mayRespond = new CountDownLatch(1);
        for (int i = 0; i < 100; i++) {
            assertEquals(Optional.empty(), service.schemas());
        }

        mayRespond.countDown();
        finishedUpdates.acquire();
        assertSchemas("First");
        assertEquals(1, requests.get());
    }

    @Test
    public void offersSavedSchemasDuringTheDownload() throws IOException, InterruptedException {
        Files.writeString(folder.resolve("symbols.json"), schemas("Saved"));
        mayRespond = new CountDownLatch(1);

        while (service.schemas().isEmpty()) {
            Thread.sleep(5);
        }

        assertSchemas("Saved");
        mayRespond.countDown();
        finishedUpdates.acquire();
        assertSchemas("First");
    }

    @Test
    public void checksAgainAfterADay() throws InterruptedException {
        update();
        type = "Second";

        now = now.plus(Duration.ofDays(1)).minusSeconds(1);
        assertNoUpdate();
        assertSchemas("First");

        now = now.plusSeconds(1);
        update();
        assertSchemas("Second");
        assertEquals(2, requests.get());
    }

    @Test
    public void triesAgainSoonAfterAFailure() throws InterruptedException {
        status = 503;
        update();
        assertEquals(Optional.empty(), service.schemas());
        status = 200;

        now = now.plus(Duration.ofMinutes(5)).minusSeconds(1);
        assertNoUpdate();
        assertEquals(Optional.empty(), service.schemas());

        now = now.plusSeconds(1);
        update();
        assertSchemas("First");
        assertEquals(2, requests.get());
    }

    @Test
    public void keepsItsSchemasAfterAFailure() throws InterruptedException {
        update();
        status = 503;

        now = now.plus(Duration.ofDays(1));
        update();
        assertSchemas("First");
        assertEquals(2, requests.get());
    }

    @Test
    public void replacesDamagedSavedSchemas() throws IOException, InterruptedException {
        Files.writeString(folder.resolve("symbols.json"), "{\"mcdoc\": ");

        update();
        assertSchemas("First");
    }

    @Test
    public void tellsListenersAboutNewSchemas() throws IOException, InterruptedException {
        Files.writeString(folder.resolve("symbols.json"), schemas("Saved"));
        var calls = new AtomicInteger();
        Runnable listener = calls::incrementAndGet;
        service.addListener(listener);

        update();
        assertEquals(2, calls.get());

        status = 503;
        now = now.plus(Duration.ofDays(1));
        update();
        assertEquals(2, calls.get());

        status = 200;
        type = "Second";
        service.removeListener(listener);
        now = now.plus(Duration.ofDays(1));
        update();
        assertSchemas("Second");
        assertEquals(2, calls.get());
    }

    @Test
    public void loadsTheIdsOfAVersion() throws InterruptedException {
        var calls = new AtomicInteger();
        service.addListener(calls::incrementAndGet);
        assertEquals(Map.of(), service.registries("26.1"));

        finishedUpdates.acquire();
        assertEquals(Map.of("item", Set.of("stick"), "tag/item", Set.of("swords")), service.registries("26.1"));
        assertEquals(1, requests.get());
        assertEquals(1, calls.get());
        assertTrue(Files.exists(folder.resolve("registries/26.1.json")));
    }

    @Test
    public void doesNotRequestIdsOfInvalidVersions() {
        for (String version : List.of("", "../26.1", "26.1/..", "${minecraft_version}", "26.1?a")) {
            assertEquals(Map.of(), service.registries(version), version);
        }

        assertEquals(0, requests.get());
    }

    private void respondWithRegistries(HttpExchange exchange) throws IOException {
        try (exchange) {
            requests.incrementAndGet();
            byte[] bytes = "{\"item\": [\"stick\"], \"tag/item\": [\"swords\"]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private void update() throws InterruptedException {
        service.schemas();
        finishedUpdates.acquire();
    }

    private void assertNoUpdate() throws InterruptedException {
        service.schemas();
        assertFalse(finishedUpdates.tryAcquire(200, TimeUnit.MILLISECONDS));
    }

    private void assertSchemas(String type) {
        assertEquals(Set.of(type), service.schemas().orElseThrow().types().keySet());
    }

    // The service reads the time on its own thread only to schedule the next update, which ends the current one.

    private Instant time() {
        Instant time = now;
        if (Thread.currentThread().isVirtual()) {
            finishedUpdates.release();
        }

        return time;
    }

    private void respond(HttpExchange exchange) throws IOException {
        try (exchange) {
            requests.incrementAndGet();
            mayRespond.await();
            byte[] bytes = schemas(type).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        }
    }

    private static String schemas(String type) {
        return "{\"mcdoc\": {\"" + type + "\": {\"kind\": \"boolean\"}}, \"mcdoc/dispatcher\": {}}";
    }
}
