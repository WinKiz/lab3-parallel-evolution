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
    // Выбираем настройки и запускаем программу.
    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.ROOT);
        run(args.length == 0 ? Settings.defaults() : Settings.fromArguments(args));
    }

    // Управляем ветвями и сохраняем результаты запуска.
    private static void run(Settings settings) throws Exception {
        BufferedImage target = Pictures.load(settings.input, settings.size);
        Pictures pictures = new Pictures(target);
        Files.createDirectories(settings.output);
        Path images = settings.snapshots ? Files.createDirectories(settings.output.resolve("images")) : null;
        Pictures.save(target, settings.output.resolve("target.png"));

        // Активные ветви и строки двух CSV-журналов.
        List<Evolution> branches = new ArrayList<>();
        List<String> checkpoints = new ArrayList<>(List.of(
                "generation,active_branches,global_fitness,best_generation,best_branch,migrants,merges"));
        List<String> similarities = new ArrayList<>(List.of("generation,branch_a,branch_b,similarity,merged"));
        // Общие счётчики за весь запуск.
        int migrants = 0;
        int merges = 0;
        long computeNanos = 0;
        // Общий рекорд и начальная оценка для сравнения.
        Best global;
        double initial;
        // Этот пул запускает ветви, а ForkJoinPool оценивает рисунки внутри ветвей.
        ExecutorService executor = settings.branches > 1
                ? Executors.newFixedThreadPool(settings.branches) : null;
        ForkJoinPool pool = settings.evaluation == Evaluation.FORK
                ? new ForkJoinPool(settings.threads) : null;
        try (executor; pool) {
            long started = System.nanoTime();
            for (int id = 0; id < settings.branches; id++) {
                branches.add(new Evolution(id, settings.population, settings.polygons, settings.generations,
                        settings.seed, pictures, settings.evaluation, pool));
            }
            // Поколение 0 — создание и оценка случайных рисунков.
            runStage(executor, branches, 0, 0);
            // Оставляем историю ветвей, которые могут выбыть после слияния.
            List<Evolution> allBranches = List.copyOf(branches);
            global = chooseBest(branches, 0, 0);
            initial = global.scored.fitness();
            computeNanos += System.nanoTime() - started;
            saveSnapshot(pictures, images, global, 0);
            // Следующий блок начинается после последнего завершённого поколения.
            for (int finished = 0; finished < settings.generations; ) {
                int end = finished + Math.min(settings.checkpoint, settings.generations - finished);
                started = System.nanoTime();
                runStage(executor, branches, finished + 1, end);
                // Сравниваем лидера текущего блока с рекордом всего запуска.
                Best candidate = chooseBest(branches, finished + 1, end);
                boolean improved = candidate.scored.fitness() > global.scored.fitness();
                if (improved) global = candidate;

                int mergedNow = 0;
                if (settings.mergeThreshold > 0 && branches.size() > 1) {
                    mergedNow = mergeSimilar(branches, pictures, settings.mergeThreshold, end, similarities);
                }
                int movedNow = settings.migrate ? shareBest(branches, global.scored) : 0;
                merges += mergedNow;
                migrants += movedNow;
                checkpoints.add("%d,%d,%.12f,%d,%d,%d,%d".formatted(end, branches.size(),
                        global.scored.fitness(), global.generation, global.branch, movedNow, mergedNow));
                computeNanos += System.nanoTime() - started;
                if (improved || end == settings.generations) {
                    saveSnapshot(pictures, images, global, end);
                }
                finished = end;
            }
            writeHistory(settings, allBranches);
        }

        Pictures.save(pictures.render(global.scored.individual()), settings.output.resolve("best.png"));
        Files.write(settings.output.resolve("checkpoints.csv"), checkpoints);
        Files.write(settings.output.resolve("similarity.csv"), similarities);
        writeRun(settings, pictures, global, initial, computeNanos, migrants, merges);
    }

    // Передаём общего лидера отстающим ветвям и считаем передачи.
    private static int shareBest(List<Evolution> branches, Scored best) {
        int transfers = 0;
        for (Evolution branch : branches) {
            if (branch.receive(best)) transfers++;
        }
        return transfers;
    }

    // Пишем настройки и результаты одного запуска.
    private static void writeRun(Settings settings, Pictures pictures, Best global, double initial,
                                 long computeNanos, int migrants, int merges) throws IOException {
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

    // Запускаем одну задачу на ветвь и ждём завершения всех задач.
    private static void runStage(ExecutorService executor, List<Evolution> branches, int from, int to)
            throws Exception {
        // Задачи меняют популяции ветвей на месте.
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

    // Находим лучшую ветвь и первое поколение блока с её итоговой оценкой.
    private static Best chooseBest(List<Evolution> branches, int start, int end) {
        Evolution winner = branches.stream().max(Comparator.comparingDouble(b -> b.best().fitness())).orElseThrow();
        Scored best = winner.best();
        int generation = start;
        while (generation < end && winner.history[generation] < best.fitness()) generation++;
        return new Best(best, generation, winner.id);
    }

    // Сравниваем картинки лидеров и объединяем похожие популяции.
    private static int mergeSimilar(List<Evolution> branches, Pictures pictures, double threshold,
                                    int generation, List<String> log) {
        int merged = 0;
        // Картинки идут в том же порядке, что и ветви.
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

    // Сохраняем картинку лидера на контрольной точке.
    private static void saveSnapshot(Pictures pictures, Path directory, Best best, int checkpoint) throws IOException {
        if (directory != null) {
            Pictures.save(pictures.render(best.scored.individual()),
                    directory.resolve("generation-%06d.png".formatted(checkpoint)));
        }
    }

    // Для каждого поколения сначала ищем общий рекорд, затем пишем строки ветвей.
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

    // Рисунок с оценкой и место, где его нашли.
    private record Best(Scored scored, int generation, int branch) {}

    // Настройки демонстрации и отдельных экспериментов.
    private record Settings(Path input, Path output, int branches, int population, int generations,
                            int checkpoint, int polygons, long seed, int size, Evaluation evaluation,
                            int threads, boolean migrate, double mergeThreshold, boolean snapshots) {
        static Settings defaults() {
            return new Settings(Path.of("data/target.png"), Path.of("results/manual"),
                    4, 80, 1000, 100, 32, 31, 128, // branches, population, generations, interval, triangles, seed, size
                    Evaluation.SEQ, 7, true, 0, true);
        }

        static Settings fromArguments(String[] args) {
            if (args.length != 14) {
                throw new IllegalArgumentException("Run Main without arguments for the standard demo."
                        + " Experiments use: input output branches population generations checkpoint"
                        + " polygons seed size SEQ|STREAM|FORK threads migrate mergeThreshold snapshots");
            }
            return new Settings(Path.of(args[0]), Path.of(args[1]), Integer.parseInt(args[2]),
                    Integer.parseInt(args[3]), Integer.parseInt(args[4]), Integer.parseInt(args[5]),
                    Integer.parseInt(args[6]), Long.parseLong(args[7]), Integer.parseInt(args[8]),
                    Evaluation.valueOf(args[9]), Integer.parseInt(args[10]), Boolean.parseBoolean(args[11]),
                    Double.parseDouble(args[12]), Boolean.parseBoolean(args[13]));
        }

        Settings {
            if (branches < 1 || population < 2 || generations < 1 || checkpoint < 1
                    || polygons < 1 || size < 0 || threads < 1
                    || !(mergeThreshold >= 0 && mergeThreshold <= 1)) {
                throw new IllegalArgumentException("Invalid settings");
            }
        }
    }
}
