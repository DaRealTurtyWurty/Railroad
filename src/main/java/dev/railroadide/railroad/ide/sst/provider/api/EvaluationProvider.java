package dev.railroadide.railroad.ide.sst.provider.api;

import dev.railroadide.railroad.ide.sst.document.api.TextRange;
import dev.railroadide.railroad.ide.sst.request.api.FeatureRequestContext;
import dev.railroadide.railroad.ide.sst.request.api.FeatureResult;

/**
 * Evaluates a selected expression on explicit request using the captured workspace.
 * Implementations run on an SST worker, observe cancellation and deadlines, and keep execution state local to
 * the request. Results contain only immutable scalars or detached previews.
 */
@FunctionalInterface
public interface EvaluationProvider {
    /**
     * Evaluates one expression without changing project state or accessing a running program.
     *
     * @param context captured inputs and execution controls
     * @param selection half-open UTF-16 offsets in the captured document
     * @return value or explanation associated with this request
     */
    FeatureResult<EvaluationResult> evaluate(FeatureRequestContext context, TextRange selection);
}
