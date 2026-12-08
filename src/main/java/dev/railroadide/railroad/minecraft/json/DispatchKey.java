package dev.railroadide.railroad.minecraft.json;

import java.util.List;

public sealed interface DispatchKey {
    record Fixed(String name) implements DispatchKey {
    }

    record Lookup(List<String> path) implements DispatchKey {
    }
}
