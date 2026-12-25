"""Compare ReorderNyte with the exact images and streams from the width gate."""
from concurrent.futures import ThreadPoolExecutor, as_completed
import json
import os
from measure import manifest, out, run

baseline = json.loads((out / "measurements.json").read_text())
if len(manifest) != 22 or set(manifest) != set(baseline):
    raise ValueError("Run the complete width study before the reorder comparison")

results = {}
with ThreadPoolExecutor(max_workers=int(os.environ.get("JOBS", 4))) as pool:
    jobs = {pool.submit(run, name, 1, "reorder_sim"): name
            for name in sorted(manifest, key=lambda n: -manifest[n]["retired"])}
    for future in as_completed(jobs):
        name = jobs[future]
        row = future.result()
        for key in ("trace", "retired", "result", "branches", "taken", "jumps", "loads", "stores"):
            if row[key] != baseline[name]["1"][key]:
                raise ValueError(f"{name} disagrees with in-order retirement on {key}")
        results[name] = row
        print(name, row["cycles"], row["retired"], row["outOfOrder"], row["trace"][:12], flush=True)
if not any(row["outOfOrder"] for row in results.values()):
    raise ValueError("No independent instruction passed a waiting older instruction")
(out / "reorder.json").write_text(json.dumps(results, indent=2, sort_keys=True) + "\n")
print("Verified all 22 ReorderNyte images and retirement streams.")
