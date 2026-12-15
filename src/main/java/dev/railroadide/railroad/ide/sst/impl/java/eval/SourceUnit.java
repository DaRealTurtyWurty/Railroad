package dev.railroadide.railroad.ide.sst.impl.java.eval;

import dev.railroadide.railroad.ide.sst.semantic.api.SemanticModel;
import org.jspecify.annotations.Nullable;

import java.nio.file.Path;

/**
 * An analyzed Java file whose code can be evaluated.
 *
 * @param path file the code belongs to, or null when it has none, such as a decompiled class
 * @param text text the model was made from
 * @param model analysis of the text
 * @param project whether this is the user's own code rather than a library's
 */
public record SourceUnit(@Nullable Path path, String text, SemanticModel model, boolean project) {
}
