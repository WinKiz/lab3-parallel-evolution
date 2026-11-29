import java.awt.image.BufferedImage;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.Future;

public final class Main {
    record Settings(Path input, Path output, int branches, int population, int generations,
                    int checkpoint, int polygons, long seed, int size, Evaluation evaluation,
                    int threads, boolean migrate, double mergeThreshold, boolean snapshots) {}

    record Best(Scored scored, int generation, int branch) {}

    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.ROOT);
        if (args.length != 14) {
            System.out.println("Usage: Main input output branches population generations checkpoint"
                    + " polygons seed size SEQ|STREAM|FORK threads migrate mergeThreshold snapshots");
            return;
        }
        Settings settings = new Settings(Path.of(args[0]), Path.of(args[1]), Integer.parseInt(args[2]),
                Integer.parseInt(args[3]), Integer.parseInt(args[4]), Integer.parseInt(args[5]),
                Integer.parseInt(args[6]), Long.parseLong(args[7]), Integer.parseInt(args[8]),
                Evaluation.valueOf(args[9]), Integer.parseInt(args[10]), Boolean.parseBoolean(args[11]),
                Double.parseDouble(args[12]), Boolean.parseBoolean(args[13]));
        if (settings.branches < 1 || settings.population < 2 || settings.generations < 1
                || settings.checkpoint < 1 || settings.polygons < 1 || settings.size < 0
                || settings.threads < 1 || !(settings.mergeThreshold >= 0 && settings.mergeThreshold <= 1)) {
            throw new IllegalArgumentException("Invalid settings");
        }
        run(settings);
    }

    private static void run(Settings settings) throws Exception {
        BufferedImage target = Pictures.load(settings.input, settings.size);
        Pictures pictures = new Pictures(target);
        Files.createDirectories(settings.output);
        Path images = settings.output.resolve("images");
        if (settings.snapshots) Files.createDirectories(images);
        Pictures.save(target, settings.output.resolve("target.png"));

        List<Evolution> branches = new ArrayList<>();
        List<String> checkpoints = new ArrayList<>();
        List<String> similarities = new ArrayList<>();
        int migrants = 0;
        int merges = 0;
        long computeNanos = 0;
        Best global;
        double initial;
        ExecutorService executor = settings.branches > 1
                ? Executors.newFixedThreadPool(settings.branches) : null;
        ForkJoinPool pool = settings.evaluation == Evaluation.FORK
                ? new ForkJoinPool(settings.threads) : null;
        try {
            long started = System.nanoTime();
            for (int id = 0; id < settings.branches; id++) {
                branches.add(new Evolution(id, settings.population, settings.polygons, settings.generations,
                        settings.seed, pictures, settings.evaluation, pool));
            }
            runStage(executor, branches, 0, 0);
            List<Evolution> allBranches = List.copyOf(branches);
            global = chooseBest(branches, 0, 0);
            initial = global.scored.fitness();
            computeNanos += System.nanoTime() - started;
            saveSnapshot(settings, pictures, images, global, 0);
            for (int finished = 0; finished < settings.generations; ) {
                int end = finished + Math.min(settings.checkpoint, settings.generations - finished);
                started = System.nanoTime();
                runStage(executor, branches, finished + 1, end);
                Best candidate = chooseBest(branches, finished + 1, end);
                boolean improved = candidate.scored.fitness() > global.scored.fitness();
                if (improved) global = candidate;

                int mergedNow = 0;
                if (settings.mergeThreshold > 0 && branches.size() > 1) {
                    mergedNow = mergeSimilar(branches, pictures, settings.mergeThreshold, end, similarities);
                }
                int movedNow = 0;
                if (settings.migrate) {
                    for (Evolution branch : branches) {
                        if (branch.receive(global.scored)) movedNow++;
                    }
                }
                merges += mergedNow;
                migrants += movedNow;
                checkpoints.add("%d,%d,%.12f,%d,%d,%d,%d".formatted(end, branches.size(),
                        global.scored.fitness(), global.generation, global.branch, movedNow, mergedNow));
                computeNanos += System.nanoTime() - started;
                if (improved || end == settings.generations) {
                    saveSnapshot(settings, pictures, images, global, end);
                }
                finished = end;
            }
            writeHistory(settings, allBranches);
        } finally {
            if (executor != null) executor.shutdownNow();
            if (pool != null) pool.shutdownNow();
        }

        Pictures.save(pictures.render(global.scored.individual()), settings.output.resolve("best.png"));
        Files.writeString(settings.output.resolve("checkpoints.csv"),
                "generation,active_branches,global_fitness,best_generation,best_branch,migrants,merges\n"
                + String.join("\n", checkpoints) + "\n");
        Files.writeString(settings.output.resolve("similarity.csv"),
                "generation,branch_a,branch_b,similarity,merged\n"
                + (similarities.isEmpty() ? "" : String.join("\n", similarities) + "\n"));
        String csv = "branches,population,generations,checkpoint,polygons,seed,width,height,evaluation,"
                + "threads,migration,merge_threshold,seconds,initial_fitness,best_fitness,best_generation,best_branch,migrants,merges\n";
        String row = "%d,%d,%d,%d,%d,%d,%d,%d,%s,%d,%b,%.4f,%.6f,%.12f,%.12f,%d,%d,%d,%d".formatted(
                settings.branches, settings.population, settings.generations, settings.checkpoint,
                settings.polygons, settings.seed, pictures.width(), pictures.height(), settings.evaluation,
                settings.threads, settings.migrate, settings.mergeThreshold, computeNanos / 1e9,
                initial, global.scored.fitness(), global.generation, global.branch, migrants, merges);
        Files.writeString(settings.output.resolve("run.csv"), csv + row + "\n");
        System.out.println(row);
    }

    private static void runStage(ExecutorService executor, List<Evolution> branches, int from, int to)
            throws Exception {
        List<Callable<Void>> tasks = new ArrayList<>();
        for (Evolution branch : branches) {
            tasks.add(() -> {
                if (from == 0) branch.initialize();
                else branch.evolve(from, to);
                return null;
            });
        }
        if (executor == null) {
            tasks.getFirst().call();
        } else {
            // All tasks finish this block before the coordinator touches any population.
            for (Future<Void> future : executor.invokeAll(tasks)) future.get();
        }
    }

    private static Best chooseBest(List<Evolution> branches, int start, int end) {
        Evolution winner = branches.stream().max(Comparator.comparingDouble(b -> b.best().fitness())).orElseThrow();
        Scored best = winner.best();
        int generation = start;
        while (generation < end && winner.history[generation] < best.fitness()) generation++;
        return new Best(best, generation, winner.id);
    }

    private static int mergeSimilar(List<Evolution> branches, Pictures pictures, double threshold,
                                    int generation, List<String> log) {
        int merged = 0;
        List<BufferedImage> rendered = new ArrayList<>();
        for (Evolution branch : branches) rendered.add(pictures.render(branch.best().individual()));
        for (int i = 0; i < branches.size(); i++) {
            for (int j = i + 1; j < branches.size(); ) {
                Evolution first = branches.get(i);
                Evolution second = branches.get(j);
                double similarity = pictures.similarity(rendered.get(i), rendered.get(j));
                boolean shouldMerge = similarity > threshold;
                log.add("%d,%d,%d,%.12f,%b".formatted(generation, first.id, second.id, similarity, shouldMerge));
                if (shouldMerge) {
                    first.merge(second);
                    branches.remove(j);
                    rendered.remove(j);
                    rendered.set(i, pictures.render(first.best().individual()));
                    merged++;
                } else {
                    j++;
                }
            }
        }
        return merged;
    }

    private static void saveSnapshot(Settings settings, Pictures pictures, Path directory,
                                     Best best, int checkpoint) throws IOException {
        if (settings.snapshots) {
            Pictures.save(pictures.render(best.scored.individual()),
                    directory.resolve("generation-%06d.png".formatted(checkpoint)));
        }
    }

    private static void writeHistory(Settings settings, List<Evolution> branches) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(settings.output.resolve("evolution.csv"))) {
            writer.write("generation,branch,best_fitness,global_best\n");
            double bestEver = 0;
            for (int generation = 0; generation <= settings.generations; generation++) {
                for (Evolution branch : branches) {
                    double value = branch.history[generation];
                    if (!Double.isNaN(value)) bestEver = Math.max(bestEver, value);
                }
                for (Evolution branch : branches) {
                    double value = branch.history[generation];
                    if (Double.isNaN(value)) continue;
                    writer.write("%d,%d,%.12f,%.12f%n".formatted(generation, branch.id, value, bestEver));
                }
            }
        }
    }
}
