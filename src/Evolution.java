import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.stream.IntStream;

// Способы оценки рисунков внутри одной ветви.
enum Evaluation { SEQ, STREAM, FORK }
// Особь вместе с её оценкой сходства с эталоном.
record Scored(Individual individual, double fitness) {}

// Одна независимая ветвь эволюции.
final class Evolution {
    // После сортировки лидер стоит первым.
    private static final Comparator<Scored> BEST_FIRST =
            Comparator.comparingDouble(Scored::fitness).reversed();

    final int id;
    // Лучший fitness по поколениям, включая начальное поколение 0.
    final double[] history;
    final int polygonLimit;
    private final Pictures pictures;
    private final int populationSize;
    private final Random random;
    private final Evaluation evaluation;
    private final ForkJoinPool pool;
    // Текущие рисунки ветви вместе с оценками.
    private List<Scored> population;

    Evolution(int id, int populationSize, int polygonLimit, int generations, long seed,
              Pictures pictures, Evaluation evaluation, ForkJoinPool pool) {
        this.id = id;
        this.history = new double[generations + 1];
        java.util.Arrays.fill(history, Double.NaN);
        this.populationSize = populationSize;
        this.polygonLimit = polygonLimit;
        // Номер ветви даёт ей собственную случайную последовательность.
        this.random = new Random(seed + 1_000_003L * id);
        this.pictures = pictures;
        this.evaluation = evaluation;
        this.pool = pool;
    }

    // Создаём и оцениваем начальную популяцию.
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

    // Сохраняем лучших и заполняем остальные места потомками.
    void evolve(int from, int to) throws InterruptedException, ExecutionException {
        // Число особей, которые переходят в следующее поколение.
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

    // Возвращаем лидера отсортированной популяции.
    Scored best() { return population.getFirst(); }

    // Принимаем общего лидера, если он лучше нашего.
    boolean receive(Scored migrant) {
        if (migrant.fitness() <= best().fitness()) return false;
        population.set(populationSize - 1, migrant);
        population.sort(BEST_FIRST);
        return true;
    }

    // Из обеих популяций оставляем лучшие особи до заданного размера.
    void merge(Evolution other) {
        List<Scored> combined = new ArrayList<>(population);
        combined.addAll(other.population);
        combined.sort(BEST_FIRST);
        population = new ArrayList<>(combined.subList(0, populationSize));
    }

    // Выбираем режим и оцениваем все переданные рисунки.
    private List<Scored> evaluate(List<Individual> individuals)
            throws InterruptedException, ExecutionException {
        // Каждый результат записывается на позицию своего рисунка.
        Scored[] scored = new Scored[individuals.size()];
        switch (evaluation) {
            case SEQ -> scoreRange(individuals, scored, 0, scored.length);
            case STREAM -> IntStream.range(0, scored.length).parallel().forEach(
                    i -> scoreRange(individuals, scored, i, i + 1));
            case FORK -> pool.submit(scoreTask(individuals, scored, 0, scored.length)).get();
        }
        return new ArrayList<>(List.of(scored));
    }

    // Оцениваем позиции от from включительно до to невключительно.
    private void scoreRange(List<Individual> individuals, Scored[] scored, int from, int to) {
        for (int i = from; i < to; i++) {
            Individual individual = individuals.get(i);
            scored[i] = new Scored(individual, pictures.fitness(individual));
        }
    }

    // Делим работу пополам, пока в задаче больше восьми рисунков.
    private ForkJoinTask<?> scoreTask(List<Individual> individuals, Scored[] scored, int from, int to) {
        return ForkJoinTask.adapt(() -> {
            if (to - from <= 8) {
                scoreRange(individuals, scored, from, to);
            } else {
                int middle = (from + to) / 2;
                ForkJoinTask.invokeAll(scoreTask(individuals, scored, from, middle),
                                       scoreTask(individuals, scored, middle, to));
            }
        });
    }

    // Турнирный отбор. Берём лучшего из трёх случайных кандидатов.
    private Individual parent() {
        int first = random.nextInt(populationSize);
        int second = random.nextInt(populationSize);
        int third = random.nextInt(populationSize);
        return population.get(Math.min(first, Math.min(second, third))).individual();
    }

    // Иногда соединяем начало одного списка с концом другого.
    private List<Triangle> cross(Individual first, Individual second) {
        List<Triangle> left = first.polygons();
        List<Triangle> right = second.polygons();
        if (random.nextDouble() >= 0.25) {
            return new ArrayList<>(left);
        }
        int cut = random.nextInt(Math.min(left.size(), right.size()) + 1);
        List<Triangle> polygons = new ArrayList<>(left.subList(0, cut));
        polygons.addAll(right.subList(cut, right.size()));
        return polygons;
    }

    // Выбираем один вариант мутации для потомка.
    private Individual mutate(List<Triangle> polygons) {
        int index = random.nextInt(polygons.size());
        Triangle old = polygons.get(index);
        switch (random.nextInt(5)) {
            case 0 -> {
                Point[] vertices = {old.a(), old.b(), old.c()};
                int vertex = random.nextInt(vertices.length);
                vertices[vertex] = move(vertices[vertex]);
                polygons.set(index, new Triangle(vertices[0], vertices[1], vertices[2],
                        old.red(), old.green(), old.blue(), old.alpha()));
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

    // Создаём треугольник со случайными вершинами, цветом и прозрачностью.
    private Triangle randomTriangle() {
        return new Triangle(point(), point(), point(), random.nextInt(256),
                random.nextInt(256), random.nextInt(256), random.nextInt(32, 201));
    }

    // Выбираем точку внутри изображения.
    private Point point() {
        return new Point(random.nextInt(pictures.width()), random.nextInt(pictures.height()));
    }

    // Сдвигаем обе координаты одной вершины.
    private Point move(Point point) {
        return new Point(shift(point.x(), Math.max(1, pictures.width() / 10), pictures.width() - 1),
                         shift(point.y(), Math.max(1, pictures.height() / 10), pictures.height() - 1));
    }

    // Случайно меняем число и удерживаем его в допустимом диапазоне.
    private int shift(int value, int radius, int maximum) {
        return Math.clamp(value + random.nextInt(-radius, radius + 1), 0, maximum);
    }
}
