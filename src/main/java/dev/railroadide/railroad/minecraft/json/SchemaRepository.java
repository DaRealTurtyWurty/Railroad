package dev.railroadide.railroad.minecraft.json;

import dev.railroadide.railroad.Services;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;

/**
 * Downloads the schemas of Minecraft's JSON files and keeps a copy on disk.
 */
public final class SchemaRepository {
    private final OkHttpClient client;
    private final String url;
    private final Path folder;
    private final Path schemaFile;
    private final Path etagFile;

    /**
     * Creates a repository. This does not access the network or the folder.
     *
     * @param client client to download with
     * @param url address of the compiled vanilla-mcdoc symbols
     * @param folder folder for the saved copy, which is created by the first download
     */
    public SchemaRepository(OkHttpClient client, String url, Path folder) {
        this.client = client;
        this.url = url;
        this.folder = folder;
        this.schemaFile = folder.resolve("symbols.json");
        this.etagFile = folder.resolve("symbols.etag");
    }

    /**
     * Reads the saved copy. If it is damaged, the next download fetches it again even if the server has nothing newer.
     *
     * @return saved schemas, or an empty optional if none have been downloaded
     * @throws IOException if the copy cannot be read or is not valid
     */
    public Optional<MinecraftSchemas> read() throws IOException {
        if (Files.notExists(schemaFile))
            return Optional.empty();

        try {
            return Optional.of(load(schemaFile));
        } catch (IOException exception) {
            Files.deleteIfExists(etagFile);
            throw exception;
        }
    }

    /**
     * Downloads the schemas and saves them, unless the saved copy is already the newest. If the download fails or is
     * not valid, the saved schemas stay as they are.
     *
     * @return downloaded schemas, or an empty optional if the saved copy is the newest
     * @throws IOException if the schemas cannot be downloaded, read or saved
     */
    public Optional<MinecraftSchemas> download() throws IOException {
        Request.Builder request = new Request.Builder()
            .url(url)
            .header("User-Agent",
                "Railroad-Team/" + Services.APPLICATION_INFO.getName() + " v" + Services.APPLICATION_INFO.getVersion());
        if (Files.exists(schemaFile) && Files.exists(etagFile)) {
            request.header("If-None-Match", Files.readString(etagFile));
        }

        try (Response response = client.newCall(request.build()).execute()) {
            if (response.code() == 304)
                return Optional.empty();

            if (!response.isSuccessful())
                throw new IOException("HTTP " + response.code() + " for " + url + ": " + response.message());

            return Optional.of(save(response));
        }
    }

    private MinecraftSchemas save(Response response) throws IOException {
        Files.createDirectories(folder);
        Path temporary = Files.createTempFile(folder, "symbols", ".tmp");
        try {
            try (InputStream body = response.body().byteStream()) {
                Files.copy(body, temporary, StandardCopyOption.REPLACE_EXISTING);
            }

            MinecraftSchemas schemas = load(temporary);
            Files.move(temporary, schemaFile, StandardCopyOption.REPLACE_EXISTING);

            String etag = response.header("ETag");
            if (etag == null) {
                Files.deleteIfExists(etagFile);
            } else {
                Files.writeString(etagFile, etag);
            }

            return schemas;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static MinecraftSchemas load(Path file) throws IOException {
        try (Reader reader = Files.newBufferedReader(file)) {
            return SchemaLoader.load(reader);
        } catch (RuntimeException exception) {
            throw new IOException("Could not read the schemas in " + file, exception);
        }
    }
}
