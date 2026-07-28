package org.postgresql.client.bench.workload;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.postgresql.client.bench.workload.impl.BatchInsertWorkload;
import org.postgresql.client.bench.workload.impl.ConnectWorkload;
import org.postgresql.client.bench.workload.impl.CopyOutWorkload;
import org.postgresql.client.bench.workload.impl.CopyWorkload;
import org.postgresql.client.bench.workload.impl.FatTxWorkload;
import org.postgresql.client.bench.workload.impl.InsertWorkload;
import org.postgresql.client.bench.workload.impl.ListenNotifyWorkload;
import org.postgresql.client.bench.workload.impl.MetadataWorkload;
import org.postgresql.client.bench.workload.impl.MixedWorkload;
import org.postgresql.client.bench.workload.impl.NullHeavyWorkload;
import org.postgresql.client.bench.workload.impl.PipelineBulkWorkload;
import org.postgresql.client.bench.workload.impl.PipelineInsertWorkload;
import org.postgresql.client.bench.workload.impl.PipelineMixedWorkload;
import org.postgresql.client.bench.workload.impl.PipelineSelectWorkload;
import org.postgresql.client.bench.workload.impl.PipelineWorkload;
import org.postgresql.client.bench.workload.impl.PreparedWorkload;
import org.postgresql.client.bench.workload.impl.ReturningWorkload;
import org.postgresql.client.bench.workload.impl.Select1Workload;
import org.postgresql.client.bench.workload.impl.SelectByIdWorkload;
import org.postgresql.client.bench.workload.impl.SelectRowsWorkload;
import org.postgresql.client.bench.workload.impl.StatementBatchWorkload;
import org.postgresql.client.bench.workload.impl.StreamWorkload;
import org.postgresql.client.bench.workload.impl.TxWorkload;
import org.postgresql.client.bench.workload.impl.TypesWorkload;
import org.postgresql.client.bench.workload.impl.UpdateWorkload;
import org.postgresql.client.bench.workload.impl.WideRowWorkload;

/**
 * Maps workload names to factories. A factory produces a fresh workload instance
 * per worker so each worker owns its own prepared statements and buffers.
 */
public final class WorkloadRegistry {

    private final Map<String, Supplier<Workload>> factories = new LinkedHashMap<>();

    public WorkloadRegistry() {
        register(ConnectWorkload::new);
        register(Select1Workload::new);
        register(SelectRowsWorkload::new);
        register(SelectByIdWorkload::new);
        register(InsertWorkload::new);
        register(UpdateWorkload::new);
        register(ReturningWorkload::new);
        register(BatchInsertWorkload::new);
        register(StatementBatchWorkload::new);
        register(PipelineWorkload::new);
        register(PipelineBulkWorkload::new);
        register(PipelineInsertWorkload::new);
        register(PipelineSelectWorkload::new);
        register(PipelineMixedWorkload::new);
        register(CopyWorkload::new);
        register(CopyOutWorkload::new);
        register(ListenNotifyWorkload::new);
        register(PreparedWorkload::new);
        register(TypesWorkload::new);
        register(WideRowWorkload::new);
        register(NullHeavyWorkload::new);
        register(StreamWorkload::new);
        register(MetadataWorkload::new);
        register(TxWorkload::new);
        register(FatTxWorkload::new);
        register(MixedWorkload::new);
    }

    private void register(Supplier<Workload> factory) {
        // Use a throwaway instance to learn the name; cheap and avoids duplicating it.
        factories.put(factory.get().name(), factory);
    }

    /**
     * Register a workload under an explicit name (used for user-supplied SQL
     * scripts, whose names are not known until runtime).
     */
    public void registerNamed(String name, Supplier<Workload> factory) {
        if (factories.containsKey(name)) {
            throw new IllegalArgumentException("duplicate workload name: " + name);
        }
        factories.put(name, factory);
    }

    public Supplier<Workload> factory(String name) {
        Supplier<Workload> f = factories.get(name);
        if (f == null) {
            throw new IllegalArgumentException(
                    "Unknown workload: " + name + " (available: " + String.join(", ", names()) + ")");
        }
        return f;
    }

    public List<String> names() {
        return new ArrayList<>(factories.keySet());
    }

    /** Resolve a comma-separated selection, expanding the special token "all". */
    public List<String> resolve(String selection) {
        List<String> result = new ArrayList<>();
        if (selection == null || selection.isBlank() || selection.equalsIgnoreCase("all")) {
            return names();
        }
        for (String part : selection.split(",")) {
            String name = part.trim();
            if (name.isEmpty()) {
                continue;
            }
            factory(name); // validate
            result.add(name);
        }
        return result;
    }
}
