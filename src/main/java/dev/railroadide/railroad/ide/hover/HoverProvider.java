package dev.railroadide.railroad.ide.hover;

import dev.railroadide.railroad.ide.sst.document.api.DocumentSnapshot;
import dev.railroadide.railroad.ide.sst.request.api.FeatureRequestContext;
import dev.railroadide.railroad.ide.sst.request.api.FeatureResult;
import org.jspecify.annotations.Nullable;

/**
 * Describes the text that the mouse points at.
 */
@FunctionalInterface
public interface HoverProvider {
    /**
     * Describes the text at an offset.
     *
     * @param snapshot document to look in
     * @param offset zero-based UTF-16 offset of the character under the mouse
     * @return description, or null if there is none
     */
    @Nullable
    HoverInfo compute(DocumentSnapshot snapshot, int offset);

    /**
     * Describes the text at an offset for one captured request.
     *
     * @param context captured workspace, document, cancellation token, and deadline
     * @param offset zero-based UTF-16 offset of the character under the mouse
     * @return result with the context and a description, which is null if there is none
     */
    default FeatureResult<HoverInfo> compute(FeatureRequestContext context, int offset) {
        context.checkActive();
        HoverInfo info = compute(context.documentSnapshot(), offset);
        context.checkActive();
        return new FeatureResult<>(context, info);
    }
}
