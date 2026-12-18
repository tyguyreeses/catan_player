# Catan PyTAG setup and record v1

Four seats; `PlaceSettlementWithRoad` is a **single** setup decision. The experiment assigns each seat a first-placement policy; all second placements and later actions use the shared control.

## Current-policy observation

`getObservationJson()` returns `{schemaVersion: 1, playerId, turnOwner, phase, round, board}`. Board has `tiles` (axial `q,r`, `type`, `number`, six `vertexIds` and `edgeIds` in local clockwise order), `vertices` (`id`, `owner`, `type`, `port`), and `roads` (`id`, `owner`). `-1` denotes an absent vertex/edge or unowned piece; null `type` means no building, null `port` means no harbor. Tile numbers are 0 for sea/desert. The ID arrays use `-1` for missing slots. Coordinates/IDs describe the current board, **not** future outcomes. Private resources, development-card hands and deck order are not included. A common index-only continuation policy may use just `phase`. This observation is not claimed to be a complete state for arbitrary later-game agents.

Vertex and road IDs are **canonical within an episode**: iterate tiles by `(r,q)` and local slots 0–5, assigning consecutive IDs on first occurrence of each TAG graph component ID (vertices and edges have independent ID spaces). This removes TAG's process-global component-ID offset, allowing exact board/descriptor comparison across resets and seeds. IDs are shared across adjacent hexes. They are not TAG's raw component IDs.

`getCatanSetupActionsJson()` returns an array of `{index, type, playerId, settlementVertexId, roadEdgeId}` for the *current* flat setup choices, in TAG's legal-list order; indices refer to `getActionMask()` and `step(index)`. It returns `[]` outside setup. Always refresh it after stepping and validate the current mask; do not execute actions by reconstructed text.

## Research record

Before `reset()`, call `configureCatanExperiment(outputPath, metadataJson)` on the Java `PyTAG` instance. `metadataJson` is a JSON object with `seatPolicies`, `controlPolicy`, and `controlSeed` supplied by Python. One finished episode writes one JSON file atomically to `outputPath`: `schemaVersion`, `gameSeed` (actual episode setup seed), `diceSeed` (`-1` means game RNG), `experiment` (metadata), `placements` (eight ordered objects with player, order, that player's placement number, canonical settlement/road IDs and action's hex/local slot), `boardAfterSetup`, `outcome`. Board is captured after the eighth placement and before the next player decision, even if TAG rolls a seven and enters Robber instead of Main. A failed or interrupted episode produces no completed file.

`outcome.scores` has one `{playerId, baseScore, victoryPointCards, finalScore}` per seat. **Use `finalScore = baseScore + victoryPointCards` for research.** `playerResults` contains TAG's terminal results; `thresholdWinnerId` is null on non-threshold endings. `totalTurns` counts ordinary turns started after setup (includes a final partial turn); `completedTurns` counts end-turn actions that actually ended a turn, and `finalTurnIncomplete` flags a final partial turn. `decisions` counts successfully applied flat Python actions, including setup. On Catan threshold wins, TAG's result is set to the threshold winner even when base-score ranking differs.

## Running

Build with `mvn package -Dmaven.test.skip=true`. Install the [upstream PyTAG client](https://github.com/martinballa/PyTAG) (its package installs JPype and NumPy), then this repo's package. Point `PYTAG_JAR_PATH` to the **absolute path** of `target/TAG-pytag.jar` and run from the repository root:

```bash
python -m pip install "git+https://github.com/martinballa/PyTAG.git" -e python-agent
export PYTAG_JAR_PATH="$PWD/target/TAG-pytag.jar"
python -m catan_agent.controller --output metrics/out/experiment-42.json --seed 42 \
  --policies production random random random --control-seed 1234
```

Each run needs a new output path; the controller refuses to overwrite an existing record. `production` scores first-placement vertices by adjacent dice pips, `random` chooses a seeded legal placement. Both use the same seeded build-biased control for every subsequent decision. The upstream Python client can silently substitute an invalid index: the controller validates *before* calling it, and Java rejects invalid flat indices as a second line of defense. The output seed is the episode's derived game seed; the controller's input seed and policy/control seed are also stored in `experiment` metadata for replay.
