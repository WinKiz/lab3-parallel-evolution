import csv
import os
from pathlib import Path
import statistics
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parent
OUT = ROOT / "results"
JAVA = ["java", "-Djava.awt.headless=true", "-Djava.util.concurrent.ForkJoinPool.common.parallelism=7",
        "-Xms128m", "-Xmx768m", "-cp", str(ROOT / "build"), "Main"]
DEFAULTS = dict(branches=4, population=60, generations=80, checkpoint=20,
                polygons=16, size=48, evaluation="SEQ", threads=7, migrate=True,
                merge_threshold=0, snapshots=False)
SEEDS = (31, 53, 79)


def run(destination, seed, **changes):
    p = DEFAULTS | changes
    values = (p["branches"], p["population"], p["generations"], p["checkpoint"],
              p["polygons"], seed, p["size"], p["evaluation"], p["threads"],
              str(p["migrate"]).lower(), p["merge_threshold"], str(p["snapshots"]).lower())
    subprocess.run(JAVA + [str(ROOT / "data" / "target.png"), str(destination), *map(str, values)],
                   check=True, stdout=subprocess.DEVNULL)
    with (destination / "run.csv").open() as file:
        return next(csv.DictReader(file))


def write_csv(path, rows):
    with path.open("w", newline="", encoding="utf-8") as file:
        writer = csv.DictWriter(file, fieldnames=rows[0].keys())
        writer.writeheader()
        writer.writerows(rows)


def main():
    OUT.mkdir(exist_ok=True)
    subprocess.run(["javac", "--release", "21", "-d", str(ROOT / "build"),
                    *(str(source) for source in sorted((ROOT / "src").glob("*.java")))], check=True)
    experiments = {
        "branches": [(str(n), dict(branches=n)) for n in (1, 2, 4, 8, 16)],
        "population": [(str(n), dict(population=n)) for n in (30, 60, 120, 240)],
        "checkpoint": [(str(n), dict(checkpoint=n)) for n in (10, 20, 40, 80)],
        "image_size": [(str(n), dict(size=n)) for n in (48, 96, 192)],
        "migration": [("on", {}), ("off", dict(migrate=False))],
        "evaluation": [(mode, dict(branches=1, evaluation=mode)) for mode in ("SEQ", "STREAM", "FORK")],
        "architecture": [
            ("A", dict(branches=4, evaluation="SEQ")),
            ("B", dict(branches=1, evaluation="FORK")),
            ("C", dict(branches=4, evaluation="FORK")),
            ("C-2", dict(branches=2, evaluation="FORK")),
            ("C-4p", dict(branches=4, evaluation="FORK", threads=4)),
            ("C-12p", dict(branches=4, evaluation="FORK", threads=12)),
        ],
        "merge": [("off", {}), ("on", dict(merge_threshold=0.84))],
    }

    rows, summaries = [], []
    with tempfile.TemporaryDirectory(dir=ROOT / "build") as scratch:
        for name, variants in experiments.items():
            for variant, changes in variants:
                print(f"{name} {variant}", flush=True)
                samples = []
                for seed in SEEDS:
                    destination = Path(scratch) / "sample"
                    row = run(destination, seed, **changes)
                    samples.append(row)
                    rows.append(dict(experiment=name, variant=variant, **row))
                    if name == "branches":
                        output = OUT / "branch-images"
                        output.mkdir(exist_ok=True)
                        (output / f"branches-{variant}-seed-{seed}.png").write_bytes(
                            (destination / "best.png").read_bytes())
                    if name == "checkpoint":
                        output = OUT / "checkpoint-history"
                        output.mkdir(exist_ok=True)
                        (output / f"checkpoint-{variant}-seed-{seed}.csv").write_bytes(
                            (destination / "checkpoints.csv").read_bytes())
                summaries.append(dict(experiment=name, variant=variant,
                    seconds_median=f"{statistics.median(float(r['seconds']) for r in samples):.6f}",
                    fitness_mean=f"{statistics.mean(float(r['best_fitness']) for r in samples):.8f}",
                    fitness_best=f"{max(float(r['best_fitness']) for r in samples):.8f}",
                    migrants_mean=f"{statistics.mean(int(r['migrants']) for r in samples):.2f}",
                    merges_mean=f"{statistics.mean(int(r['merges']) for r in samples):.2f}"))
                write_csv(OUT / "benchmark.csv", rows)
                write_csv(OUT / "summary.csv", summaries)
    run(OUT / "sequential", 31, branches=1, snapshots=True)
    run(OUT / "merge-example", 31, merge_threshold=0.84)
    run(OUT / "final", 31, branches=4, population=80, generations=1000, checkpoint=100,
        polygons=32, size=128, snapshots=True)
    (OUT / "final" / "result.png").write_bytes((OUT / "final" / "best.png").read_bytes())
    (OUT / "environment.txt").write_text(
        f"Logical processors: {os.cpu_count()}\n" + subprocess.run(
            ["java", "-version"], capture_output=True, text=True, check=True).stderr, encoding="utf-8")


if __name__ == "__main__":
    main()
