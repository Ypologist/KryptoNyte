"""Compare architectural events, permitting changes in latency and stalls."""
from concurrent.futures import ThreadPoolExecutor, as_completed
import json
import os

from measure import manifest, out, run

baseline = json.loads((out / "measurements.json").read_text())
if len(manifest) != 22 or set(manifest) != set(baseline):
    raise ValueError("Run the full width study first")

results = {}
with ThreadPoolExecutor(max_workers=int(os.environ.get("JOBS", 4))) as pool:
    jobs = {pool.submit(run, name, 1, "issuecycle_sim"): name
            for name in sorted(manifest, key=lambda k: -manifest[k]["retired"])}
    for job in as_completed(jobs):
        name = jobs[job]
        row = job.result()
        control = baseline[name]["1"]
        keys = "retired result trace branches jumps taken loads stores".split()
        changed = [k for k in keys if row[k] != control[k]]
        if changed:
            raise ValueError(f"{name} differs from width one on {changed}")
        results[name] = row
        print(name, row["cycles"], row["retired"], row["trace"][:12], flush=True)
(out / "cycle.json").write_text(json.dumps(results, indent=2, sort_keys=True) + "\n")
print("Verified all 22 architectural results and retirement streams.")
