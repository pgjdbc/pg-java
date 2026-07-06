package com.jackdb.pgjava.bench.output;

import com.jackdb.pgjava.bench.core.RunResult;
import java.util.List;
import java.util.Map;

/** Renders benchmark results to some destination/format. */
public interface Reporter {

    /**
     * @param environment ordered key/value metadata describing the run
     * @param results     one entry per measured workload
     */
    void report(Map<String, String> environment, List<RunResult> results);
}
