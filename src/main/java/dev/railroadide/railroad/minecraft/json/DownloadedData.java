package dev.railroadide.railroad.minecraft.json;

import dev.railroadide.railroad.Railroad;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.Optional;

/**
 * Keeps the contents of a downloaded file in memory and updates them in the background.
 *
 * @param <T> contents of the file
 */
public final class DownloadedData<T> {
    private static final Duration UPDATE_INTERVAL = Duration.ofDays(1);
    private static final Duration RETRY_DELAY = Duration.ofMinutes(5);

    private final DownloadedFile<T> file;
    private final InstantSource clock;
    private final Runnable onChange;
    private Instant nextUpdate = Instant.MIN;
    private volatile Optional<T> contents = Optional.empty();

    /**
     * Creates the data. This does not load anything until the contents are first requested.
     *
     * @param file source of the contents
     * @param clock clock that decides when to look for an update
     * @param onChange called on a background thread whenever newer contents are loaded
     */
    public DownloadedData(DownloadedFile<T> file, InstantSource clock, Runnable onChange) {
        this.file = file;
        this.clock = clock;
        this.onChange = onChange;
    }

    /**
     * Gets the newest contents that are loaded, without waiting. If an update is due, this also starts one in the
     * background: a day after the last successful one, or a few minutes after a failed one.
     *
     * @return loaded contents, or an empty optional if none are loaded yet
     */
    public Optional<T> get() {
        startUpdateIfDue();
        return contents;
    }

    private synchronized void startUpdateIfDue() {
        if (clock.instant().isBefore(nextUpdate))
            return;

        nextUpdate = Instant.MAX;
        Thread.ofVirtual().name("railroad-minecraft-data").start(this::update);
    }

    private void update() {
        Duration delay = RETRY_DELAY;
        try {
            if (contents.isEmpty()) {
                readSaved();
            }

            file.download().ifPresent(this::replaceContents);
            delay = UPDATE_INTERVAL;
        } catch (IOException exception) {
            Railroad.LOGGER.warn("Failed to update Minecraft data", exception);
        } finally {
            scheduleNextUpdate(delay);
        }
    }

    private void readSaved() {
        try {
            file.read().ifPresent(this::replaceContents);
        } catch (IOException exception) {
            Railroad.LOGGER.warn("Failed to read saved Minecraft data", exception);
        }
    }

    private void replaceContents(T loaded) {
        contents = Optional.of(loaded);
        onChange.run();
    }

    private synchronized void scheduleNextUpdate(Duration delay) {
        nextUpdate = clock.instant().plus(delay);
    }
}
