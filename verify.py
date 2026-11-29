import csv
from pathlib import Path
import subprocess
import tempfile

from PIL import Image

ROOT = Path(__file__).resolve().parent
RESULTS = ROOT / "results"


def rows(path):
    with path.open() as file:
        return list(csv.DictReader(file))


def verify_image(folder):
    record = rows(folder / "run.csv")[0]
    with Image.open(folder / "target.png") as target, Image.open(folder / "best.png") as best:
        assert best.size == target.size == (int(record["width"]), int(record["height"]))
        first = target.convert("RGB").tobytes()
        second = best.convert("RGB").tobytes()
    fitness = 1 - sum(abs(a - b) for a, b in zip(first, second)) / (255 * len(first))
    assert abs(fitness - float(record["best_fitness"])) < 1e-11
    history = rows(folder / "evolution.csv")
    global_values = [float(row["global_best"]) for row in history]
    assert global_values == sorted(global_values)
    assert global_values[-1] == float(record["best_fitness"])
    assert max(int(row["generation"]) for row in history) == int(record["generations"])


def main():
    baseline = None
    with tempfile.TemporaryDirectory(dir=ROOT / "build") as scratch:
        for mode in ("SEQ", "STREAM", "FORK"):
            folder = Path(scratch) / mode
            subprocess.run(["java", "-Djava.util.concurrent.ForkJoinPool.common.parallelism=4",
                            "-cp", str(ROOT / "build"), "Main", str(ROOT / "data" / "target.png"),
                            str(folder), "4", "20", "13", "4", "10", "31", "32", mode, "4",
                            "true", "0.01", "false"], check=True, stdout=subprocess.DEVNULL)
            verify_image(folder)
            checkpoints = rows(folder / "checkpoints.csv")
            assert [int(row["generation"]) for row in checkpoints] == [4, 8, 12, 13]
            assert int(checkpoints[0]["active_branches"]) == 1
            assert int(checkpoints[0]["merges"]) == 3
            assert all(int(row["active_branches"]) == 1 for row in checkpoints[1:])
            assert (folder / "similarity.csv").read_text().count(",true") == 3
            history = (folder / "evolution.csv").read_bytes()
            if baseline is None:
                baseline = history
            else:
                assert history == baseline
    for folder in ("sequential", "merge-example", "final"):
        verify_image(RESULTS / folder)
    final = RESULTS / "final"
    assert (final / "best.png").read_bytes() == (final / "result.png").read_bytes()
    assert int(rows(RESULTS / "merge-example" / "run.csv")[0]["merges"]) > 0
    measurements = rows(RESULTS / "benchmark.csv")
    for row in measurements:
        assert 0 <= float(row["initial_fitness"]) <= float(row["best_fitness"]) <= 1
        assert float(row["seconds"]) > 0
    print(f"PASS: reproducible SEQ/STREAM/FORK history, continued evolution after merge, "
          f"PNG and independent fitness checks, {len(measurements)} benchmark runs.")


if __name__ == "__main__":
    main()
