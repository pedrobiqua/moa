package moa.tasks;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import com.github.javacliparser.FileOption;
import com.github.javacliparser.FloatOption;
import com.github.javacliparser.IntOption;
import com.github.javacliparser.MultiChoiceOption;
import com.yahoo.labs.samoa.instances.Instance;
import com.yahoo.labs.samoa.instances.Instances;

import moa.classifiers.lazy.neighboursearch.*;
import moa.core.Example;
import moa.core.ObjectRepository;
import moa.options.ClassOption;
import moa.streams.ExampleStream;

public class SwappingKDTreeEvaluation extends MainTask {

    private static final long serialVersionUID = 1L;

    private static final int EXP_CORRECTNESS = 0;
    private static final int EXP_PERFORMANCE = 1;

    // =========================================================
    // Algoritmos disponíveis (a ordem define o índice do switch)
    // =========================================================
    private static final int ALGO_SWAPPING = 0;
    private static final int ALGO_LINEAR = 1;
    private static final int ALGO_MOA_KDTREE = 2;
    private static final int ALGO_INCADES = 3;
    private static final int ALGO_IKDTREE = 4;

    private static final String[] ALGORITHMS = {
            "SWAPPING_KDTREE", "LINEAR", "MOA_KDTREE", "INCADES", "IKDTREE" };

    // =========================================================
    // Opções do experimento
    // =========================================================
    public MultiChoiceOption experimentOption = new MultiChoiceOption(
            "experiment", 'e',
            "Experiment to run.",
            new String[] { "CORRECTNESS", "PERFORMANCE" },
            new String[] {
                    "Compare the chosen structure against linear search.",
                    "Measure query and update time of the chosen structure only." },
            EXP_CORRECTNESS);

    public MultiChoiceOption algorithmOption = new MultiChoiceOption(
            "algorithm", 'a',
            "Nearest-neighbour structure to evaluate.",
            ALGORITHMS,
            new String[] {
                    "Swapping KD-Tree (proposed).",
                    "MOA LinearNNSearch over the sliding window.",
                    "MOA KDTree, rebuilt from the window at every update.",
                    "INCADES (not implemented yet).",
                    "IKD-Tree (not implemented yet)." },
            ALGO_SWAPPING);

    public ClassOption streamOption = new ClassOption(
            "stream", 's',
            "Stream to evaluate on.",
            ExampleStream.class,
            "generators.RandomTreeGenerator");

    public IntOption kOption = new IntOption(
            "k", 'k',
            "Number of nearest neighbours.",
            3, 1, Integer.MAX_VALUE);

    public IntOption windowSizeOption = new IntOption(
            "windowSize", 'w',
            "Size of the sliding window.",
            10000, 1, Integer.MAX_VALUE);

    public IntOption maxInstancesOption = new IntOption(
            "maxInstances", 'i',
            "Maximum number of instances to process (warm-up included).",
            1000000, 1, Integer.MAX_VALUE);

    public IntOption warmupOption = new IntOption(
            "warmup", 'u',
            "Instances processed before measuring starts (PERFORMANCE only). "
                    + "They run the same queries and updates but are not timed. "
                    + "Ideally >= windowSize.",
            5000, 0, Integer.MAX_VALUE);

    public MultiChoiceOption outputModeOption = new MultiChoiceOption(
            "outputMode", 'm',
            "How PERFORMANCE results are saved.",
            new String[] { "SUMMARY", "INTERVALS" },
            new String[] {
                    "One CSV row per run, with the totals.",
                    "One CSV row per block of instances (for time plots)." },
            0);

    public IntOption intervalOption = new IntOption(
            "interval", 'n',
            "Block size, in measured instances, for outputMode INTERVALS.",
            1000, 1, Integer.MAX_VALUE);

    public FloatOption toleranceOption = new FloatOption(
            "tolerance", 't',
            "Tolerance used when comparing distances (CORRECTNESS only).",
            1e-9, 0.0, 1.0);

    public FileOption outputFileOption = new FileOption(
            "outputFile", 'o',
            "CSV file where PERFORMANCE results are appended (required for PERFORMANCE).",
            null, "csv", true);

    // =========================================================
    // Ponto de entrada
    // =========================================================
    @Override
    protected Object doMainTask(TaskMonitor monitor, ObjectRepository repository) {

        final int algo = this.algorithmOption.getChosenIndex();
        final int k = this.kOption.getValue();
        final int windowSize = this.windowSizeOption.getValue();
        final long maxInstances = this.maxInstancesOption.getValue();

        if (k > windowSize) {
            throw new IllegalArgumentException(
                    "k (" + k + ") must be <= windowSize (" + windowSize + ")");
        }

        switch (this.experimentOption.getChosenIndex()) {

            case EXP_PERFORMANCE:
                String path = this.outputFileOption.getValue();
                if (path == null || path.trim().isEmpty()) {
                    throw new IllegalArgumentException(
                            "Option -o (outputFile) is required for the PERFORMANCE experiment.");
                }
                final int warmup = this.warmupOption.getValue();
                if (warmup >= maxInstances) {
                    throw new IllegalArgumentException(
                            "warmup (" + warmup + ") must be < maxInstances (" + maxInstances + ")");
                }
                return runPerformanceExperiment(monitor, algo, k, windowSize, maxInstances, warmup,
                        this.outputModeOption.getChosenIndex() == 1,
                        this.intervalOption.getValue(), path);

            case EXP_CORRECTNESS:
            default:
                return runCorrectnessExperiment(monitor, algo, k, windowSize, maxInstances,
                        this.toleranceOption.getValue());
        }
    }

    // =============================================================
    // Interface comum: toda estrutura avaliada passa por aqui.
    // Para adicionar uma nova (INCADES, IKD-Tree): crie um adaptador
    // que implemente esta interface e instancie em createStructure().
    // =============================================================
    private interface NNStructure {

        /** Faz a estrutura refletir a janela atual: insere 'instance' e remove a mais antiga. */
        void update(Instance instance) throws Exception;

        Instances kNearestNeighbours(Instance target, int k) throws Exception;

        /** Número de instâncias atualmente na janela da estrutura. */
        int size();
    }

    // Swapping KD-Tree: update incremental nativo
    private static class SwappingAdapter implements NNStructure {

        private final SwappingKDTrees tree;

        SwappingAdapter(SwappingKDTrees tree) {
            this.tree = tree;
        }

        @Override
        public void update(Instance instance) throws Exception {
            tree.update(instance);
        }

        @Override
        public Instances kNearestNeighbours(Instance target, int k) throws Exception {
            return tree.kNearestNeighbours(target, k);
        }

        @Override
        public int size() {
            return tree.getQueueSize();
        }
    }

    // Estruturas do MOA sem update incremental (Linear, KDTree):
    // o update mantém a janela e chama setInstances(window), que
    // reconstrói/reinicializa a estrutura a cada instância.
    private static class WindowedAdapter implements NNStructure {

        private final NearestNeighbourSearch search;
        private final Instances window;
        private final int windowSize;

        WindowedAdapter(NearestNeighbourSearch search, Instances header, int windowSize)
                throws Exception {
            this.search = search;
            this.windowSize = windowSize;
            this.window = new Instances(header, windowSize);

            // Mesmas condições de distância usadas na verificação de corretude
            DistanceFunction distanceFn = search.getDistanceFunction();
            distanceFn.setDontNormalize(true);
            search.setDistanceFunction(distanceFn);
        }

        @Override
        public void update(Instance instance) throws Exception {
            if (window.numInstances() >= windowSize) {
                window.delete(0);
            }
            window.add(instance);
            search.setInstances(window);
        }

        @Override
        public Instances kNearestNeighbours(Instance target, int k) throws Exception {
            return search.kNearestNeighbours(target, k);
        }

        @Override
        public int size() {
            return window.numInstances();
        }
    }

    private static class IKDTreeAdapter implements NNStructure {

        private final IKDTree search;
        private final Instances window;
        private final int windowSize;

        public IKDTreeAdapter(IKDTree search, Instances header, int windowSize) {
            this.search = search;
            this.windowSize = windowSize;
            this.window = new Instances(header, windowSize);
        }

        @Override
        public void update(Instance instance) throws Exception {
            if (window.numInstances() >= windowSize) {
                Instance removed = window.get(0);
                search.delete(removed);
            }
            window.add(instance);
            search.update(instance);
        }

        @Override
        public Instances kNearestNeighbours(Instance target, int k) throws Exception {
            return null;
        }

        @Override
        public int size() {
            return window.numInstances();
        }
    }

    public static class IncadesAdapter implements NNStructure {

        // TODO: Implementar o Incades novamente. Adicionando aqui a forma de buscar e atualizar a estrutura.

        @Override
        public void update(Instance instance) throws Exception {

        }

        @Override
        public Instances kNearestNeighbours(Instance target, int k) throws Exception {
            return null;
        }

        @Override
        public int size() {
            return 0;
        }
    }

    private NNStructure createStructure(int algo, Instances header, int windowSize) {
        try {
            switch (algo) {

                case ALGO_SWAPPING: {
                    SwappingKDTrees tree = new SwappingKDTrees(windowSize);
                    tree.setInstances(header);
                    return new SwappingAdapter(tree);
                }

                case ALGO_LINEAR:
                    return new WindowedAdapter(new LinearNNSearch(), header, windowSize);

                case ALGO_MOA_KDTREE:
                    return new WindowedAdapter(new KDTree(), header, windowSize);

                case ALGO_INCADES:
                    throw new UnsupportedOperationException(
                            ALGORITHMS[algo] + " is not implemented yet. "
                                    + "Add it in createStructure().");
                case ALGO_IKDTREE:
                    // TODO: O IKDTREE ainda está com bugs
//                    IKDTree ikdtree = new IKDTree();
//                    ikdtree.setInstances(header);
//                    return new IKDTreeAdapter(ikdtree, header, windowSize);
                    throw new UnsupportedOperationException(
                            ALGORITHMS[algo] + " is not implemented yet. "
                                    + "Add it in createStructure().");

                default:
                    throw new IllegalArgumentException("Unknown algorithm index: " + algo);
            }
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Error initializing " + ALGORITHMS[algo], e);
        }
    }

    // =============================================================
    // EXPERIMENTO 1: corretude (estrutura escolhida vs Linear NN)
    // =============================================================
    private String runCorrectnessExperiment(TaskMonitor monitor, int algo, int k,
                                            int windowSize, long maxInstances, double tolerance) {

        final String algoName = ALGORITHMS[algo];

        monitor.setCurrentActivity("Correctness: " + algoName + " vs Linear NN...", -1.0);

        ExampleStream<?> stream =
                (ExampleStream<?>) getPreparedClassOption(this.streamOption);

        NNStructure structure = createStructure(algo, stream.getHeader(), windowSize);

        // Oráculo: busca linear sobre a janela
        Instances window = new Instances(stream.getHeader(), windowSize);
        LinearNNSearch linear = new LinearNNSearch();
        DistanceFunction distanceFn = linear.getDistanceFunction();
        distanceFn.setDontNormalize(true);

        try {
            linear.setDistanceFunction(distanceFn);
            linear.setInstances(window);
        } catch (Exception e) {
            throw new RuntimeException("Error initializing Linear NN", e);
        }

        long processed = 0;
        long comparisons = 0;
        long inconsistencies = 0;
        long ties = 0;
        long errors = 0;

        while (stream.hasMoreInstances() && processed < maxInstances) {

            if (monitor.taskShouldAbort()) {
                break;
            }

            Example<?> example = stream.nextInstance();
            Instance target = (Instance) example.getData();

            try {
                if (window.numInstances() >= k) {

                    Instances kdResults = structure.kNearestNeighbours(target, k);
                    Instances linResults = linear.kNearestNeighbours(target, k);
                    comparisons++;

                    if (!sameDistances(target, kdResults, linResults,
                            distanceFn, tolerance)) {
                        inconsistencies++;
//                        reportInconsistency(processed, target, kdResults, linResults);
                    } else if (!sameInstances(kdResults, linResults, tolerance)) {
                        ties++;
                    }
                }

                structure.update(target);

                if (window.numInstances() >= windowSize) {
                    window.delete(0);
                }
                window.add(target);
                linear.setInstances(window);

            } catch (Exception e) {
                errors++;
                e.printStackTrace();
            }

            processed++;

            if (processed % 1000 == 0) {
                monitor.setCurrentActivityFractionComplete(
                        (double) processed / maxInstances);
            }
        }

        String summary = String.format(Locale.ROOT,
                "algorithm=%s | k=%d | window=%d | processed=%d | comparisons=%d | "
                        + "inconsistencies=%d | ties=%d | errors=%d",
                algoName, k, windowSize, processed, comparisons,
                inconsistencies, ties, errors);

        System.out.println("\n========== SUMMARY (CORRECTNESS) ==========");
        System.out.println(summary);
        System.out.println(inconsistencies == 0 && errors == 0
                ? "RESULT: " + algoName + " consistent with Linear NN"
                : "RESULT: PROBLEMS DETECTED");
        System.out.println("===========================================\n");

        return summary;
    }

    // =============================================================
    // EXPERIMENTO 2: desempenho (tempo) da estrutura escolhida, com aquecimento
    // =============================================================
    private String runPerformanceExperiment(TaskMonitor monitor, int algo, int k,
                                            int windowSize, long maxInstances, long warmup,
                                            boolean intervalMode, int interval, String outputPath) {

        final String algoName = ALGORITHMS[algo];

        monitor.setCurrentActivity("Performance: " + algoName + "...", -1.0);

        ExampleStream<?> stream =
                (ExampleStream<?>) getPreparedClassOption(this.streamOption);

        NNStructure structure = createStructure(algo, stream.getHeader(), windowSize);

        final String streamCsv =
                this.streamOption.getValueAsCLIString().replace("\"", "\"\"");

        long processed = 0;       // total (aquecimento + medição)
        long measured = 0;        // só medição
        long queries = 0;
        long errors = 0;
        long queryTimeNs = 0;
        long updateTimeNs = 0;

        // Acumuladores do bloco atual (modo INTERVALS)
        long ivInstances = 0, ivQueries = 0, ivQueryNs = 0, ivUpdateNs = 0;
        int ivIndex = 0;
        List<String> intervalRows = new ArrayList<>();

        while (stream.hasMoreInstances() && processed < maxInstances) {

            if (monitor.taskShouldAbort()) {
                break;
            }

            Example<?> example = stream.nextInstance();
            Instance target = (Instance) example.getData();
            final boolean measuring = processed >= warmup;

            long qNs = 0;
            boolean queried = false;
            long uNs = 0;

            try {
                if (structure.size() >= k) {
                    long t0 = System.nanoTime();
                    structure.kNearestNeighbours(target, k);
                    qNs = System.nanoTime() - t0;
                    queried = true;
                }

                long t1 = System.nanoTime();
                structure.update(target);
                uNs = System.nanoTime() - t1;

            } catch (Exception e) {
                errors++;
                e.printStackTrace();
            }

            processed++;

            if (measuring) {
                measured++;
                queryTimeNs += qNs;
                updateTimeNs += uNs;
                if (queried) {
                    queries++;
                }

                if (intervalMode) {
                    ivInstances++;
                    ivQueryNs += qNs;
                    ivUpdateNs += uNs;
                    if (queried) {
                        ivQueries++;
                    }

                    if (ivInstances == interval) {
                        intervalRows.add(intervalRow(algoName, streamCsv, k, windowSize, ++ivIndex,
                                processed, ivInstances, ivQueries, ivQueryNs, ivUpdateNs));
                        ivInstances = 0;
                        ivQueries = 0;
                        ivQueryNs = 0;
                        ivUpdateNs = 0;
                    }
                }
            }

            if (processed % 1000 == 0) {
                monitor.setCurrentActivityFractionComplete(
                        (double) processed / maxInstances);
            }
        }

        // Último bloco parcial (stream acabou ou foi cancelado)
        if (intervalMode && ivInstances > 0) {
            intervalRows.add(intervalRow(algoName, streamCsv, k, windowSize, ++ivIndex,
                    processed, ivInstances, ivQueries, ivQueryNs, ivUpdateNs));
        }

        // ---------------------------------------------------------
        // Métricas totais (apenas da fase medida)
        // ---------------------------------------------------------
        double queryS = queryTimeNs / 1e9;
        double updateS = updateTimeNs / 1e9;
        double totalS = queryS + updateS;

        double queriesPerSec = queryS > 0 ? queries / queryS : 0.0;
        double instancesPerSec = totalS > 0 ? measured / totalS : 0.0;
        double avgQueryUs = queries > 0 ? (queryTimeNs / 1e3) / queries : 0.0;
        double avgUpdateUs = measured > 0 ? (updateTimeNs / 1e3) / measured : 0.0;

        if (measured == 0) {
            System.err.println("WARNING: no instances were measured (stream ended during warm-up).");
        }

        // ---------------------------------------------------------
        // Gravação (só depois da medição, para não interferir nos tempos)
        // ---------------------------------------------------------
        if (intervalMode) {
            writeCsvLines(outputPath, INTERVAL_CSV_HEADER, intervalRows);
        } else {
            String csvLine = String.format(Locale.ROOT,
                    "%s,%s,\"%s\",%d,%d,%d,%d,%d,%d,%.6f,%.6f,%.6f,%.3f,%.3f,%.2f,%.2f,%d",
                    LocalDateTime.now(), algoName, streamCsv,
                    k, windowSize, warmup, processed, measured, queries,
                    queryS, updateS, totalS,
                    avgQueryUs, avgUpdateUs,
                    queriesPerSec, instancesPerSec, errors);
            List<String> rows = new ArrayList<>();
            rows.add(csvLine);
            writeCsvLines(outputPath, SUMMARY_CSV_HEADER, rows);
        }

        String summary = String.format(Locale.ROOT,
                "algorithm=%s | k=%d | window=%d | warmup=%d | measured=%d | queries=%d | "
                        + "query=%.3fs (%.2f us/q) | update=%.3fs (%.2f us/upd) | "
                        + "total=%.3fs | errors=%d",
                algoName, k, windowSize, warmup, measured, queries,
                queryS, avgQueryUs, updateS, avgUpdateUs, totalS, errors);

        System.out.println("\n========== SUMMARY (PERFORMANCE) ==========");
        System.out.println(summary);
        if (intervalMode) {
            System.out.println("Mode: INTERVALS (" + intervalRows.size()
                    + " rows, " + interval + " instances each)");
        } else {
            System.out.println("Mode: SUMMARY");
        }
        System.out.println("Results appended to: " + outputPath);
        System.out.println("===========================================\n");

        return summary;
    }

    // =============================================================
    // Linha de CSV de um bloco de instâncias
    // =============================================================
    private String intervalRow(String algoName, String streamCsv, int k, int windowSize, int index,
                               long streamPosition, long instances, long queries,
                               long queryNs, long updateNs) {

        double queryS = queryNs / 1e9;
        double updateS = updateNs / 1e9;
        double totalS = queryS + updateS;
        double avgQueryUs = queries > 0 ? (queryNs / 1e3) / queries : 0.0;
        double avgUpdateUs = instances > 0 ? (updateNs / 1e3) / instances : 0.0;
        double queriesPerSec = queryS > 0 ? queries / queryS : 0.0;
        double instancesPerSec = totalS > 0 ? instances / totalS : 0.0;

        return String.format(Locale.ROOT,
                "%s,\"%s\",%d,%d,%d,%d,%d,%d,%.6f,%.6f,%.6f,%.3f,%.3f,%.2f,%.2f",
                algoName, streamCsv, k, windowSize, index, streamPosition, instances, queries,
                queryS, updateS, totalS,
                avgQueryUs, avgUpdateUs, queriesPerSec, instancesPerSec);
    }

    // =============================================================
    // Escrita do CSV (append; cabeçalho só se o arquivo for novo/vazio)
    // =============================================================
    private static final String SUMMARY_CSV_HEADER =
            "timestamp,algorithm,stream,k,window_size,warmup,instances_total,instances_measured,queries,"
                    + "query_time_s,update_time_s,total_time_s,"
                    + "avg_query_us,avg_update_us,"
                    + "queries_per_s,instances_per_s,errors";

    private static final String INTERVAL_CSV_HEADER =
            "algorithm,stream,k,window_size,interval,stream_position,instances,queries,"
                    + "query_time_s,update_time_s,total_time_s,"
                    + "avg_query_us,avg_update_us,"
                    + "queries_per_s,instances_per_s";

    private void writeCsvLines(String path, String header, List<String> lines) {
        File file = new File(path);
        File parent = file.getAbsoluteFile().getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }

        boolean writeHeader = !file.exists() || file.length() == 0;

        try (PrintWriter out = new PrintWriter(new FileWriter(file, true))) {
            if (writeHeader) {
                out.println(header);
            }
            for (String line : lines) {
                out.println(line);
            }
        } catch (IOException e) {
            throw new RuntimeException("Could not write output file: " + path, e);
        }
    }

    // =============================================================
    // Helpers do experimento de corretude
    // =============================================================
    private boolean sameDistances(
            Instance target,
            Instances kdResults,
            Instances linResults,
            DistanceFunction distanceFn,
            double tolerance) {

        if (kdResults == null || linResults == null
                || kdResults.numInstances() != linResults.numInstances()) {
            return false;
        }

        double[] kd = distances(target, kdResults, distanceFn);
        double[] lin = distances(target, linResults, distanceFn);

        for (int i = 0; i < kd.length; i++) {
            if (Math.abs(kd[i] - lin[i]) > tolerance) {
                return false;
            }
        }
        return true;
    }

    private double[] distances(Instance target, Instances results,
                               DistanceFunction distanceFn) {
        double[] d = new double[results.numInstances()];
        for (int i = 0; i < d.length; i++) {
            d[i] = distanceFn.distance(target, results.instance(i));
        }
        Arrays.sort(d);
        return d;
    }

    private boolean sameInstances(Instances a, Instances b, double tolerance) {

        if (a.numInstances() != b.numInstances()) {
            return false;
        }

        boolean[] matched = new boolean[b.numInstances()];

        for (int i = 0; i < a.numInstances(); i++) {
            boolean found = false;
            for (int j = 0; j < b.numInstances(); j++) {
                if (!matched[j]
                        && sameInstance(a.instance(i), b.instance(j), tolerance)) {
                    matched[j] = true;
                    found = true;
                    break;
                }
            }
            if (!found) {
                return false;
            }
        }
        return true;
    }

    private boolean sameInstance(Instance a, Instance b, double tolerance) {

        if (a.numAttributes() != b.numAttributes()) {
            return false;
        }

        for (int i = 0; i < a.numAttributes(); i++) {
            boolean ma = a.isMissing(i), mb = b.isMissing(i);
            if (ma && mb) continue;
            if (ma || mb) return false;
            if (Math.abs(a.value(i) - b.value(i)) > tolerance) return false;
        }
        return true;
    }

    private void reportInconsistency(
            long index, Instance target,
            Instances kdResults, Instances linResults) {

        System.out.println("\n========== INCONSISTENCY at instance " + index + " ==========");
//        System.out.println("Target:\n" + target);
//        System.out.println("KD-Tree results:\n" + kdResults);
//        System.out.println("Linear NN results:\n" + linResults);
//        System.out.println("=======================================\n");
    }

    @Override
    public Class<?> getTaskResultType() {
        return String.class;
    }
}