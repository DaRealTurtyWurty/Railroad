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
import java.util.function.Function;

/**
 * Downloads a JSON file and keeps a copy on disk.
 *
 * @param <T> contents of the file
 */
public final class DownloadedFile<T> {
    private final OkHttpClient client;
    private final String url;
    private final Path folder;
    private final Function<Reader, T> loader;
    private final Path savedFile;
    private final Path etagFile;

    /**
     * Creates a file. This does not access the network or the folder.
     *
     * @param client client to download with
     * @param url address of the file
     * @param folder folder for the saved copy, which is created by the first download
     * @param name name of the saved copy without its extension
     * @param loader reads the contents, and can throw any runtime exception if they are not valid
     */
    public DownloadedFile(
        OkHttpClient client,
        String url,
        Path folder,
        String name,
        Function<Reader, T> loader
    ) {
        this.client = client;
        this.url = url;
        this.folder = folder;
        this.loader = loader;
        this.savedFile = folder.resolve(name + ".json");
        this.etagFile = folder.resolve(name + ".etag");
    }

    /**
     * Reads the saved copy. If it is damaged, the next download fetches it again even if the server has nothing newer.
     *
     * @return saved contents, or an empty optional if none have been downloaded
     * @throws IOException if the copy cannot be read or is not valid
     */
    public Optional<T> read() throws IOException {
        if (Files.notExists(savedFile))
            return Optional.empty();

        try {
            return Optional.of(load(savedFile));
        } catch (IOException exception) {
            Files.deleteIfExists(etagFile);
            throw exception;
        }
    }

    /**
     * Downloads the file and saves it, unless the saved copy is already the newest. If the download fails or is
     * not valid, the saved copy stays as it is.
     *
     * @return downloaded contents, or an empty optional if the saved copy is the newest
     * @throws IOException if the file cannot be downloaded, read or saved
     */
    public Optional<T> download() throws IOException {
        Request.Builder request = new Request.Builder()
            .url(url)
            .header("User-Agent",
                "Railroad-Team/" + Services.APPLICATION_INFO.getName() + " v" + Services.APPLICATION_INFO.getVersion());
        if (Files.exists(savedFile) && Files.exists(etagFile)) {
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

    private T save(Response response) throws IOException {
        Files.createDirectories(folder);
        Path temporary = Files.createTempFile(folder, "download", ".tmp");
        try {
            try (InputStream body = response.body().byteStream()) {
                Files.copy(body, temporary, StandardCopyOption.REPLACE_EXISTING);
            }

            T contents = load(temporary);
            Files.move(temporary, savedFile, StandardCopyOption.REPLACE_EXISTING);

            String etag = response.header("ETag");
            if (etag == null) {
                Files.deleteIfExists(etagFile);
            } else {
                Files.writeString(etagFile, etag);
            }

            return contents;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private T load(Path file) throws IOException {
        try (Reader reader = Files.newBufferedReader(file)) {
            return loader.apply(reader);
        } catch (RuntimeException exception) {
            throw new IOException("Could not read the contents of " + file, exception);
        }
    }
}
