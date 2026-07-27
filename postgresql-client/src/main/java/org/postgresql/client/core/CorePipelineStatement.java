package org.postgresql.client.core;

/**
 * The driver's {@link PgPipelineStatement}: a {@link PipelineHandle} whose read method asks the
 * pipeline for this statement's result. Everything else it carries -- the Sync section, the response
 * lifecycle, the read-ahead buffer -- is the base class's and is driven by the pipeline's reader.
 */
final class CorePipelineStatement extends PipelineHandle implements PgPipelineStatement {

    private final CorePipeline pipeline;

    CorePipelineStatement(CorePipeline pipeline, int section) {
        super(section);
        this.pipeline = pipeline;
    }

    @Override
    public PgResultStream results() {
        return pipeline.resultsFor(this);
    }
}
