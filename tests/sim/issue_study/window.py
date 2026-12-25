"""Compare the speculative window with the exact images and streams from the width gate."""
from concurrent.futures import ThreadPoolExecutor, as_completed
import json
import os
import sys
from measure import manifest, out, run

baseline = json.loads((out / "measurements.json").read_text())
if len(manifest) != 22 or set(manifest) != set(baseline):
    raise ValueError("Run the complete width study before the reorder comparison")

config = sys.argv[1]
width = {"specu": 2, "unified": 2, "early": 2, "combined": 2, "balanced": 2,
         "pair32": 2, "quad32": 4, "quad64": 4, "deep": 4, "retimed": 4, "credit": 4,
         "names72": 4, "names76": 4, "drain": 4,
         "fusion": 4, "fusion2": 4, "indexed": 4,
         "stream": 4, "sustained": 4, "btb": 4, "btbif": 4, "ras": 4, "stack": 4, "ahead": 4, "checkpoint": 4, "prefix": 4, "relay": 4, "tandem": 4, "tagwatch": 4, "scout": 4, "coupled": 4, "tag": 4}[config]
# The timing-only variant must reproduce every counter and retirement digest.
control = {"balanced": "combined", "retimed": "deep"}.get(config)
reference = json.loads((out / f"{control}.json").read_text()) if control else None
if reference is not None and reference.keys() != manifest.keys():
    raise ValueError(f"An exact 22-image {control} baseline is required for {config}")
results = {}
with ThreadPoolExecutor(max_workers=int(os.environ.get("JOBS", 4))) as pool:
    jobs = {pool.submit(run, name, width, config + "_sim"): name
            for name in sorted(manifest, key=lambda n: -manifest[n]["retired"])}
    for future in as_completed(jobs):
        name = jobs[future]
        row = future.result()
        for key in ("trace", "retired", "result", "branches", "taken", "jumps", "loads", "stores"):
            if row[key] != baseline[name]["1"][key]:
                raise ValueError(f"{name} disagrees with in-order retirement on {key}")
        # An execute-stage redirect can itself be killed by an older miss.
        retired_misses = row.get("retiredMisses", row["redirects"])
        if (row["recoveries"] != retired_misses or retired_misses > row["redirects"]
                or row["peakIssue"] > width):
            raise ValueError(f"Inconsistent redirect or issue events in {name}")
        if reference is not None and row != reference[name]:
            keys = row.keys() | reference[name].keys()
            changed = sorted(k for k in keys if row.get(k) != reference[name].get(k))
            raise ValueError(f"{name} disagrees with {control} on {changed}")
        results[name] = row
        print(name, row["cycles"], row["retired"], row["bypass"], row["trace"][:12], flush=True)
if not any(row["bypass"] for row in results.values()):
    raise ValueError("No independent instruction passed a waiting older instruction")
(out / f"{config}.json").write_text(json.dumps(results, indent=2, sort_keys=True) + "\n")
print("Verified all 22 speculative images and retirement streams.")
