package dev.railroadide.railroad.minecraft.json;

import dev.railroadide.railroad.Railroad;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Keeps the schemas of Minecraft's JSON files in memory and updates them in the background.
 */
public final class SchemaService {
    private static final Duration UPDATE_INTERVAL = Duration.ofDays(1);
    private static final Duration RETRY_DELAY = Duration.ofMinutes(5);

    private final SchemaRepository repository;
    private final InstantSource clock;
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private Instant nextUpdate = Instant.MIN;
    private volatile Optional<MinecraftSchemas> schemas = Optional.empty();

    /**
     * Creates a service. This does not load anything until the schemas are first requested.
     *
     * @param repository source of the schemas
     * @param clock clock that decides when to look for an update
     */
    public SchemaService(SchemaRepository repository, InstantSource clock) {
        this.repository = repository;
        this.clock = clock;
    }

    /**
     * Gets the newest schemas that are loaded, without waiting. If an update is due, this also starts one in the
     * background: a day after the last successful one, or a few minutes after a failed one.
     *
     * @return loaded schemas, or an empty optional if none are loaded yet
     */
    public Optional<MinecraftSchemas> schemas() {
        startUpdateIfDue();
        return schemas;
    }

    /**
     * Adds a listener that is called whenever newer schemas are loaded.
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

    private synchronized void startUpdateIfDue() {
        if (clock.instant().isBefore(nextUpdate))
            return;

        nextUpdate = Instant.MAX;
        Thread.ofVirtual().name("railroad-minecraft-schemas").start(this::update);
    }

    private void update() {
        Duration delay = RETRY_DELAY;
        try {
            if (schemas.isEmpty()) {
                readSaved();
            }

            repository.download().ifPresent(this::replaceSchemas);
            delay = UPDATE_INTERVAL;
        } catch (IOException exception) {
            Railroad.LOGGER.warn("Failed to update the Minecraft schemas", exception);
        } finally {
            scheduleNextUpdate(delay);
        }
    }

    private void readSaved() {
        try {
            repository.read().ifPresent(this::replaceSchemas);
        } catch (IOException exception) {
            Railroad.LOGGER.warn("Failed to read the saved Minecraft schemas", exception);
        }
    }

    private void replaceSchemas(MinecraftSchemas loaded) {
        schemas = Optional.of(loaded);
        listeners.forEach(Runnable::run);
    }

    private synchronized void scheduleNextUpdate(Duration delay) {
        nextUpdate = clock.instant().plus(delay);
    }
}
