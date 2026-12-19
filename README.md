# AE2 Crafting Plan Improve

AE2 Crafting Plan Improve is a NeoForge addon for Applied Energistics 2. It ports the AE2S Crafting Plan Improve to Minecraft 1.21.1 and focuses on two user-visible improvements:

- Better crafting plan calculation for complex and recursive processing patterns.
- Force-start incomplete plans, so you can submit a plan that is missing some inputs and supply them into the CPU later.

Instead of re-simulating the same pattern branches repeatedly, the planner builds a graph, solves recursive SCCs with a local planning pass, and memoizes reusable results. This makes recursive and multi-path plans more stable and faster to calculate.

Effect: in [Circulate233/PatternTest](https://github.com/Circulate233/PatternTest), a test mod that constructs an extreme crafting tree, the native AE algorithm takes about 43 seconds to calculate the plan (Note: This data was obtained on the author's device.). With this mod, the first calculation takes about 80 ms, and subsequent cached calculations take under 20 ms.

For the vast majority of cases, the calculation will always be completed within 5ms.

## Upstream

This project is based on [AppliedEnergistics/Applied-Energistics-2](https://github.com/AppliedEnergistics/Applied-Energistics-2).

The improved planner comes from [Applied-Energistics-2-Supergiant](https://github.com/FormlessDragon/Applied-Energistics-2-Supergiant). Version 1.2.3 adapts the [temporary crafting fixes](https://github.com/FormlessDragon/Applied-Energistics-2-Supergiant/commit/8b10497dd46df7e73f1892b629ca937ec890680c). Each terminal request plans its ingredients together, shares available stock and intermediate products across them, and keeps temporary recipes out of the network's shared caches.

## Features

* Improved crafting planner based on the upstream graph/SCC calculation branch.
* Reusable indexed graphs for acyclic recipes with a single producer and exact inputs.
* Alternative recipes can free shared stock across multiple branches. Incomplete plans switch only between equally preferred recipes and only when no material shortage increases.
* Cyclic conversions use external production costs and available surplus when selecting a route.
* Shared assembler input accounting and fallback to alternative recipes when a producer becomes unavailable.
* Support for positive-net recursive processing patterns(A -> B,B -> 2A).
* CPU replay and plan repair for competing finite stock conversions, with a compressed execution order when needed.
* Batch planning for partially returned catalysts, growing catalysts, reusable containers, and assembler tool lifetimes.
* Complete-grid assembler validation, including substitutions, crafting hooks, and actual stacked remainders.
* Force-start incomplete crafting plans from the crafting confirmation screen.
* Pseudo Crafting Card upgrade for Pattern Providers.
* Temporary pseudo crafting from the Crafting Terminal.
* Persistence for pseudo inventory, waiting inputs, recursive state, and temporary providers.
* Configurable graph optimization, memoization cache, calculation pausing, recursive reserves, and performance metrics.

## Compatibility

* Minecraft 1.21.1
* NeoForge 21.1.244
* Applied Energistics 2 19.2.17 or later in the 19.x series (built against 19.2.20)
* Java 21

## Planner regression tests

Run `./gradlew test` to check the bundled AE2S TDS snapshot with fresh and reused caches. The test checks
the requested output, CPU replay, per-material limits and recipe counts against the upstream reference.
The dataset intentionally lacks some materials. To verify the exported execution order independently, run
`python src/test/python/verify_snapshot_plan.py build/reports/plan-snapshot/result.json`.
