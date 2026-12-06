"""Verify an exported snapshot plan without loading the Java planner or expanding craft counts.

Usage: python src/test/python/verify_snapshot_plan.py PLAN.json [VALIDATION.json]
"""

import hashlib
import json
import sys
from collections import Counter
from pathlib import Path


def amounts(items):
    result = Counter()
    for item in items:
        assert item["count"] >= 0
        result[item["key"]] += item["count"]
    return result


def append(delta, peak, next_delta, next_peak, repetitions):
    assert repetitions > 0
    for key, need in next_peak.items():
        required = need + max(0, -next_delta[key]) * (repetitions - 1) - delta[key]
        peak[key] = max(peak[key], required)
    for key, change in next_delta.items():
        delta[key] += change * repetitions


def verify(path):
    raw = path.read_bytes()
    plan = json.loads(raw)
    assert plan["calculationCompleted"] and plan["status"] == "planned"
    source = Path(plan["sourceFile"])
    assert hashlib.sha256(source.read_bytes()).hexdigest() == plan["sourceSha256"]
    original = json.loads(source.read_bytes())
    assert plan["root"] == original["root"] and plan["stock"] == original["stock"]
    recipes = {recipe["patternIndex"]: recipe for recipe in plan["patterns"]}
    assert len(recipes) == len(plan["patterns"])
    for index, recipe in recipes.items():
        assert all(recipe.get(key) == value for key, value in original["patterns"][index].items()), "Changed source recipe"
    expected = Counter({index: recipe["crafts"] for index, recipe in recipes.items()})
    actual = Counter()
    flows = {}
    for index, recipe in recipes.items():
        inputs = amounts(recipe["resolvedInputs"])
        delta = amounts(recipe["resolvedOutputsIncludingReturns"])
        delta.subtract(inputs)
        flows[index] = delta, inputs
    total_delta, total_peak = Counter(), Counter()
    for batch in plan["dispatchOrder"]:
        if not batch["ordered"]:
            inputs, outputs = set(), set()
            for step in batch["steps"]:
                recipe = recipes[step["patternIndex"]]
                inputs.update(item["key"] for item in recipe["resolvedInputs"] if item["count"] > 0)
                outputs.update(item["key"] for item in recipe["resolvedOutputsIncludingReturns"] if item["count"] > 0)
            assert not inputs.intersection(outputs), "Unordered block contains a producer/consumer dependency"
        delta, peak = Counter(), Counter()
        for step in batch["steps"]:
            index, crafts = step["patternIndex"], step["crafts"]
            change, need = flows[index]
            append(delta, peak, change, need, crafts)
            actual[index] += crafts * batch["repetitions"]
        append(total_delta, total_peak, delta, peak, batch["repetitions"])
    assert actual == expected, "Dispatch counts differ from the reported recipe counts"
    supply = Counter()
    for field in ("usedItems", "emittedItems", "missingItems"):
        supply.update(amounts(plan[field]))
    for key, need in total_peak.items():
        assert supply[key] >= need, f"Insufficient startup/prefix stock: {key}"
    final = supply.copy()
    final.update(total_delta)
    assert all(value >= 0 for value in final.values()), "Negative final inventory"
    assert final[plan["rootKey"]] >= plan["root"]["count"], "Requested output is not delivered"
    return {
        "passed": True,
        "method": "Independent Python integer prefix-flow verification of every compressed execution batch",
        "planSha256": hashlib.sha256(raw).hexdigest(),
        "sourceSha256": plan["sourceSha256"],
        "selectedPatterns": len(recipes),
        "totalCrafts": sum(actual.values()),
        "compressedBatches": len(plan["dispatchOrder"]),
        "missingKinds": len(plan["missingItems"]),
        "finalRootAmount": final[plan["rootKey"]],
        "allPrefixWithdrawalsCovered": True,
        "allCraftCountsMatch": True,
        "allFinalBalancesNonnegative": True,
        "originalPatternDefinitionsUnchanged": True,
    }


if __name__ == "__main__":
    result = verify(Path(sys.argv[1]))
    encoded = json.dumps(result, indent=2, ensure_ascii=False) + "\n"
    if len(sys.argv) > 2:
        Path(sys.argv[2]).write_text(encoded, encoding="utf-8")
    print(encoded)
