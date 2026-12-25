"""The staged scalar must preserve every width-one event, including cycle count."""
from concurrent.futures import ThreadPoolExecutor, as_completed
import json
import os

from measure import manifest, out, run

baseline = json.loads((out / "measurements.json").read_text())
if len(manifest) != 22 or set(manifest) != set(baseline):
    raise ValueError("Run the full width study first")

results = {}
with ThreadPoolExecutor(max_workers=int(os.environ.get("JOBS", 4))) as pool:
    jobs = {pool.submit(run, name, 1, "issuestaged_sim"): name
            for name in sorted(manifest, key=lambda k: -manifest[k]["retired"])}
    for job in as_completed(jobs):
        name = jobs[job]
        row = job.result()
        control = baseline[name]["1"]
        if row != control:
            changed = sorted(k for k in row.keys() | control.keys() if row.get(k) != control.get(k))
            raise ValueError(f"{name} differs from width one on {changed}")
        results[name] = row
        print(name, row["cycles"], row["retired"], row["trace"][:12], flush=True)
(out / "staged.json").write_text(json.dumps(results, indent=2, sort_keys=True) + "\n")
print("Verified all 22 width-one counter sets and retirement streams.")
