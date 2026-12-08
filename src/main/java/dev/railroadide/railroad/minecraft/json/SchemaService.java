package dev.railroadide.railroad.minecraft.json;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import okhttp3.OkHttpClient;

import java.io.Reader;
import java.nio.file.Path;
import java.time.InstantSource;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;

/**
 * Provides the schemas of Minecraft's JSON files and the IDs that they can use. Both are downloaded in the background
 * when they are first requested.
 */
public final class SchemaService {
    private static final Pattern VERSION = Pattern.compile("[0-9][0-9A-Za-z._-]*");
    private static final TypeToken<Map<String, Set<String>>> REGISTRIES = new TypeToken<>() {
    };

    private final OkHttpClient client;
    private final String url;
    private final Path folder;
    private final InstantSource clock;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private final DownloadedData<MinecraftSchemas> schemas;
    private final Map<String, DownloadedData<Map<String, Set<String>>>> registries = new ConcurrentHashMap<>();

    /**
     * Creates a service. This does not load anything.
     *
     * @param client client to download with
     * @param url address of the Spyglass API, without a slash at the end
     * @param folder folder for saved copies
     * @param clock clock that decides when to look for an update
     */
    public SchemaService(OkHttpClient client, String url, Path folder, InstantSource clock) {
        this.client = client;
        this.url = url;
        this.folder = folder;
        this.clock = clock;
        this.schemas = new DownloadedData<>(new DownloadedFile<>(client, url + "/vanilla-mcdoc/symbols", folder,
            "symbols", SchemaLoader::load), clock, this::notifyListeners);
    }

    /**
     * Gets the newest schemas that are loaded, without waiting.
     *
     * @return loaded schemas, or an empty optional if none are loaded yet
     */
    public Optional<MinecraftSchemas> schemas() {
        return schemas.get();
    }

    /**
     * Gets the IDs in each registry of a Minecraft version, without waiting. This also includes resources such as
     * {@code model} and tags such as {@code tag/item}.
     *
     * @param version ID of a Minecraft version
     * @return IDs without their {@code minecraft} namespace by registry, or an empty map if none are loaded yet
     */
    public Map<String, Set<String>> registries(String version) {
        if (!VERSION.matcher(version).matches())
            return Map.of();

        return registries.computeIfAbsent(version, this::createRegistries).get().orElse(Map.of());
    }

    private DownloadedData<Map<String, Set<String>>> createRegistries(String version) {
        return new DownloadedData<>(new DownloadedFile<>(client, url + "/mcje/versions/" + version + "/registries",
            folder.resolve("registries"), version, SchemaService::loadRegistries), clock, this::notifyListeners);
    }

    private static Map<String, Set<String>> loadRegistries(Reader reader) {
        return Map.copyOf(new Gson().fromJson(reader, REGISTRIES));
    }

    /**
     * Adds a listener that is called whenever newer schemas or IDs are loaded.
     *
     * @param listener listener to call on a background thread
     */
    public void addListener(Runnable listener) {
        listeners.add(listener);
    }

    /**
     * Removes a listener. This does nothing if it was not added.
     *
     * @param listener listener to remove
     */
    public void removeListener(Runnable listener) {
        listeners.remove(listener);
    }

    private void notifyListeners() {
        listeners.forEach(Runnable::run);
    }
}
