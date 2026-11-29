import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinPool;
import java.util.stream.IntStream;

enum Evaluation { SEQ, STREAM, FORK }
record Scored(Individual individual, double fitness) {}

final class Evolution {
    private static final Comparator<Scored> BEST_FIRST =
            Comparator.comparingDouble(Scored::fitness).reversed();

    final int id;
    final double[] history;
    final int polygonLimit;
    private final Pictures pictures;
    private final int populationSize;
    private final Random random;
    private final Evaluation evaluation;
    private final ForkJoinPool pool;
    private List<Scored> population;

    Evolution(int id, int populationSize, int polygonLimit, int generations, long seed,
              Pictures pictures, Evaluation evaluation, ForkJoinPool pool) {
        this.id = id;
        this.history = new double[generations + 1];
        java.util.Arrays.fill(history, Double.NaN);
        this.populationSize = populationSize;
        this.polygonLimit = polygonLimit;
        this.random = new Random(seed + 1_000_003L * id);
        this.pictures = pictures;
        this.evaluation = evaluation;
        this.pool = pool;
    }

    void initialize() throws InterruptedException, ExecutionException {
        List<Individual> initial = new ArrayList<>();
        for (int i = 0; i < populationSize; i++) {
            List<Triangle> triangles = new ArrayList<>();
            int count = random.nextInt(Math.max(1, polygonLimit / 2), polygonLimit + 1);
            for (int j = 0; j < count; j++) triangles.add(randomTriangle());
            initial.add(new Individual(triangles));
        }
        population = evaluate(initial);
        population.sort(BEST_FIRST);
        history[0] = best().fitness();
    }

    void evolve(int from, int to) throws InterruptedException, ExecutionException {
        int eliteCount = Math.max(1, populationSize / 10);
        for (int generation = from; generation <= to; generation++) {
            List<Individual> children = new ArrayList<>();
            for (int i = eliteCount; i < populationSize; i++) {
                Individual first = parent();
                Individual second = parent();
                children.add(mutate(cross(first, second)));
            }
            List<Scored> next = new ArrayList<>(population.subList(0, eliteCount));
            next.addAll(evaluate(children));
            next.sort(BEST_FIRST);
            population = next;
            history[generation] = best().fitness();
        }
    }

    Scored best() { return population.getFirst(); }

    boolean receive(Scored migrant) {
        if (migrant.fitness() <= best().fitness()) return false;
        population.set(populationSize - 1, migrant);
        population.sort(BEST_FIRST);
        return true;
    }

    void merge(Evolution other) {
        List<Scored> combined = new ArrayList<>(population);
        combined.addAll(other.population);
        combined.sort(BEST_FIRST);
        population = new ArrayList<>(combined.subList(0, populationSize));
    }

    private List<Scored> evaluate(List<Individual> individuals)
            throws InterruptedException, ExecutionException {
        Scored[] scored = new Scored[individuals.size()];
        switch (evaluation) {
            case SEQ -> scoreRange(individuals, scored, 0, scored.length);
            case STREAM -> IntStream.range(0, scored.length).parallel().forEach(
                    i -> scoreRange(individuals, scored, i, i + 1));
            case FORK -> pool.submit(new ScoreTask(individuals, scored, 0, scored.length)).get();
        }
        return new ArrayList<>(List.of(scored));
    }

    private void scoreRange(List<Individual> individuals, Scored[] scored, int from, int to) {
        for (int i = from; i < to; i++) {
            Individual individual = individuals.get(i);
            scored[i] = new Scored(individual, pictures.fitness(individual));
        }
    }

    private final class ScoreTask extends java.util.concurrent.RecursiveAction {
        private final List<Individual> individuals;
        private final Scored[] scored;
        private final int from;
        private final int to;

        ScoreTask(List<Individual> individuals, Scored[] scored, int from, int to) {
            this.individuals = individuals;
            this.scored = scored;
            this.from = from;
            this.to = to;
        }

        @Override protected void compute() {
            if (to - from <= 8) {
                scoreRange(individuals, scored, from, to);
                return;
            }
            int middle = (from + to) / 2;
            invokeAll(new ScoreTask(individuals, scored, from, middle),
                      new ScoreTask(individuals, scored, middle, to));
        }
    }

    private Individual parent() {
        int first = random.nextInt(populationSize);
        int second = random.nextInt(populationSize);
        int third = random.nextInt(populationSize);
        return population.get(Math.min(first, Math.min(second, third))).individual();
    }

    private List<Triangle> cross(Individual first, Individual second) {
        List<Triangle> polygons = new ArrayList<>(first.polygons());
        if (random.nextDouble() < 0.25) {
            int cut = random.nextInt(Math.min(polygons.size(), second.polygons().size()) + 1);
            polygons.subList(cut, polygons.size()).clear();
            polygons.addAll(second.polygons().subList(cut, second.polygons().size()));
        }
        return polygons;
    }

    private Individual mutate(List<Triangle> polygons) {
        int index = random.nextInt(polygons.size());
        Triangle old = polygons.get(index);
        switch (random.nextInt(5)) {
            case 0 -> {
                Point a = old.a();
                Point b = old.b();
                Point c = old.c();
                switch (random.nextInt(3)) {
                    case 0 -> a = move(a);
                    case 1 -> b = move(b);
                    case 2 -> c = move(c);
                }
                polygons.set(index, new Triangle(a, b, c, old.red(), old.green(), old.blue(), old.alpha()));
            }
            case 1 -> polygons.set(index, new Triangle(old.a(), old.b(), old.c(),
                    shift(old.red(), 25, 255), shift(old.green(), 25, 255),
                    shift(old.blue(), 25, 255), old.alpha()));
            case 2 -> polygons.set(index, new Triangle(old.a(), old.b(), old.c(),
                    old.red(), old.green(), old.blue(), shift(old.alpha(), 30, 255)));
            case 3 -> {
                if (polygons.size() < polygonLimit) polygons.add(random.nextInt(polygons.size() + 1), randomTriangle());
            }
            case 4 -> {
                if (polygons.size() > 1) polygons.remove(index);
            }
        }
        return new Individual(polygons);
    }

    private Triangle randomTriangle() {
        return new Triangle(point(), point(), point(), random.nextInt(256),
                random.nextInt(256), random.nextInt(256), random.nextInt(32, 201));
    }

    private Point point() {
        return new Point(random.nextInt(pictures.width()), random.nextInt(pictures.height()));
    }

    private Point move(Point point) {
        return new Point(shift(point.x(), Math.max(1, pictures.width() / 10), pictures.width() - 1),
                         shift(point.y(), Math.max(1, pictures.height() / 10), pictures.height() - 1));
    }

    private int shift(int value, int radius, int maximum) {
        return Math.clamp(value + random.nextInt(-radius, radius + 1), 0, maximum);
    }
}
