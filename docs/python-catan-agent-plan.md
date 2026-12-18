# Python Catan Initial-Settlement Research — Framework Plan

**Implementation status:** The four-seat PyTAG runner, setup observation/descriptors, Java experiment recorder, scoring fix, and targeted tests are implemented. See `protocol/catan-setup-v1.md` for the actual v1 schema and run instructions. The spike and proposed-file sections below document the design history; they are not a statement that Catan remains unsupported.

## 1. Research question and scope

Build a four-seat Python-controlled TAG Catan runner for experiments on **the first settlement decision**. At launch, assign a different *first-settlement policy* to each seat. TAG generates the board and legal actions, applies actions, and decides when the game ends. A Python controller chooses indices from TAG's current legal-action list. No search or trained policy is implemented in this framework phase.

**Important scope distinction:** Standard four-player Catan setup gives each player **two** settlement placements, in snake order. TAG's default flat setup action, `PlaceSettlementWithRoad`, chooses a settlement **and its adjacent road together**. The experimental policy chooses the first setup action for its seat (settlement plus road); a fixed, shared control policy chooses the second setup action and all subsequent decisions. Record all eight placements **in execution order** and one completed-board snapshot **after the eighth placement**, before any further player decision. The snapshot includes both settlement and road ownership. Do not attribute second-placement or later decisions to the tested policy. A later experiment can explicitly add a separate second-placement policy or a settlement-only choice if the rules/action space allow it; neither is silently included in the first-settlement experiment.

Do **not** label this “full-information Catan”: the research intervention is the first settlement, not an alternate game rule. The Python controller may receive an explicit, versioned snapshot of the **current** Catan state and let policies select fields later. Document exactly which fields are present; an algorithm that uses information normally hidden from players cannot be compared as a restricted-information agent. In particular, distinguish current state from advance knowledge of future deck draws or RNG outcomes; do not silently feed future outcomes to placement policies just because they are present in Java. No mandatory Python-side filter is needed for the first version, but add one at the controller boundary if experiments later require enforced visibility. Keep the common continuation policy's inputs and behavior identical across conditions.

## 2. Integration decision and completed feasibility spike

**Use PyTAG** for this first version. The goal is one step-driven game with four Python-controlled seats and a small Java-side experiment recorder, not `core.Game.run()` listeners, adviser events, tournaments, or its built-in accounting. The external [PyTAG client](https://github.com/martinballa/PyTAG) (`pytag/pyTAG.py`) offers `MultiAgentPyTAG`, `getPlayerID()`, `reset()` and `step()` via JPype. The Python controller owns the step loop; TAG's `CatanForwardModel` remains authoritative for rules. PyTAG does **not** run `Game.run()` or automatically supply its lifecycle/listeners. Reconsider the `AbstractPlayer` fallback only if those become actual requirements.

**Spike results:** An initial JShell construction failed because `FeatureExtractors.Catan` is absent. A temporary prototype registered Catan, supplied a minimal JSON observation (`playerId`, phase, round), and added flat-action handling to PyTAG. Using `PYTAG_JAR_PATH` and `MultiAgentPyTAG(["python"] * 4, game_id="Catan", obs_type="json")`, one seed-42 game finished in 678 selected actions; all four players acted (164/155/166/193 decisions). Setup, main and robber phases, discards, builds, robber moves and dev-card play occurred. At every step, the mask length equaled the Java action-list length; the prototype cleared both at termination and rejected Java indices `-1` and `len(actions)` before applying an action. A separate Deep-action-space probe selected `DeepPlaceSettlementThenRoad`, observed its `BuildRoad` follow-up choices for the same player, then advanced to the next player. The probe proved control-flow feasibility, **not** a complete observation schema, stable action descriptions, deterministic replay, or a research result.

At the time of the spike, temporary Java sources were removed and Catan was not yet supported by the rebuilt jar. The one-off spike scripts remain outside the repository; the production Java/Python code and regression tests described in the implementation-status note above now replace them.

## 3. Architecture and decisions per turn

1. Python starts `MultiAgentPyTAG` with four `"python"` sentinels and the locally built jar (`PYTAG_JAR_PATH`). Store one independently configured first-settlement policy instance per seat, plus a documented shared control policy for every other decision. Allow reproducible per-policy seeds.
2. `reset()` yields an observation and the acting `playerId`. Track setup decisions **per seat**, not merely the global number of setup steps: the first `PlaceSettlementWithRoad` selected for that seat belongs to its experimental policy; the second belongs to the control policy. Verify how to distinguish these decisions from actual TAG state/history rather than assuming a player-order schedule. If using Deep actions, the first policy must also choose the road follow-up or a documented shared road policy must do so; start with TAG's default flat setup actions to keep the intervention unambiguous.
3. At the targeted decision, send the policy the current observation and ordered setup-action descriptions; receive an index. At all other decisions, select an index using the same control policy for all four seats and every experimental condition. A deterministic legal baseline or a seeded random baseline is sufficient to run the framework; document its behavior, particularly trade offers and end-turn actions, so games do not hang. This baseline is experimental infrastructure, not a proposed search algorithm.
4. Validate the chosen index as an integer (not a bool), nonnegative, in range, and valid in the **current** mask; Java independently checks bounds and maps the index back to the exact current TAG action. The upstream Python client's `step()` may silently replace some invalid actions with random legal ones, and NumPy accepts negative indices: never rely on that fallback. After each step, refresh the acting seat, observation, action descriptions and mask; stop cleanly at terminal state.
5. Java records each *successfully applied* flat setup action with its global order (1–8), seat and placement number for that seat (1 or 2), canonical settlement vertex ID and road edge ID; optionally include the action's hex/local vertex/edge for debugging. For four seats the expected seat order is 0, 1, 2, 3, 3, 2, 1, 0. Immediately after recording placement 8, save the completed-board snapshot exactly once, before the next player decision. The transition may already roll dice; snapshot board geometry and placed pieces, not an implied pre-roll resource state. At game end, finalize the same per-game record with winner/result per seat, each player's **final score including victory-point cards**, score components for verification, and duration. Keep reporting data separate from policy inputs.

### Observation and legal-action boundary

Serialize an explicit JSON DTO, **not** a Java object graph. Supply the Python controller with the current board (hex coordinates/types/number tokens/ports), stable vertex/edge IDs and their occupancy/ownership, setup order, player data and other current-state fields that can be specified accurately. A setup policy can initially receive the same DTO and choose which fields to use; document visibility caveats rather than claiming competitive fairness. Define coordinates and null/absent values in a versioned contract. A compact later-phase observation is acceptable if the shared baseline needs no more; do not promise a complete current-state snapshot without testing field coverage. Keep future deck order, RNG state and unrevealed future outcomes out of the research-policy DTO by default; if truly needed for debugging, expose them separately and explicitly opt in. If different visibility modes are added later, enforce them at the controller/observation boundary, not solely by asking policies to ignore fields.

Expose each **setup** choice as an ordered `{index, type, parameters}` record with settlement vertex and road edge represented by stable board IDs (or a canonical equivalent). Indices must correspond to PyTAG's current action list, not reconstructed actions. Other Catan actions can initially be chosen by index by the common control policy, without implementing descriptive encoders for every class. If a later algorithm scores those actions, extend the descriptor contract and tests explicitly. Reject missing/ambiguous setup descriptors and stale indices; no lossy `toString()` execution protocol.

### Per-game reporting contract

Write **one versioned JSON file per game**, not one JSON file per placement. Include `schemaVersion`, game/board/dice seed(s) actually used, the mapping of player IDs to first-placement policy names/configuration and common control policy/seed, an ordered `placements` array of exactly eight entries, `boardAfterSetup`, and `outcome`. Each placement stores `{order, playerId, placementNumberForPlayer, settlementVertexId, roadEdgeId}` plus optional original hex/local indices. The board stores tiles with coordinates/types/numbers/ports, settlement/city vertex IDs and owners, and road edge IDs and owners; a compact graph mapping may be included to make IDs interpretable. Save the snapshot once on the setup-to-main transition, not after a first pass of four placements. Verify the fourth player appears twice in succession in the usual four-player setup order; do not infer the sequence from IDs alone.

`outcome` contains each player's TAG result (`WIN_GAME`, `LOSE_GAME`, or draw) and **finalScore = getGameScore(playerId) + getVictoryPoints()[playerId]**. This combined value is the primary score for comparisons and reporting; retain `baseScore` and `victoryPointCards` only as auditable components. **Verify TAG's winner semantics before relying on the result field:** Catan checks `getGameScore(player) + getVictoryPoints()[player]` for the victory threshold, but generic `endGame()` ranks players using `getGameScore()` (which excludes those victory points). Record the player who actually triggered the victory threshold as `thresholdWinnerId` where applicable, separately from TAG's result; investigate/fix any discrepancy rather than silently calling the base-score leader the winner. Handle timeout/draw outcomes without a threshold winner. Define `totalTurns` as the number of ordinary player turns **started after setup**, including a final turn that ends in victory before an end-turn action; also store `completedTurns`, `finalTurnIncomplete` and total action decisions as diagnostics. Track actual main-game turn starts/completions, including round boundaries, explicitly in the Java recorder; `getCurrentPlayer()` can change for negotiations, and the final `turnCounter` resets each round and includes setup turns. No Java `Game.run()` timing/metrics equivalence is claimed, and the Python policies do not need access to reporting fields.

Illustrative structure (array contents abbreviated):

```json
{
  "schemaVersion": 1,
  "gameSeed": 42,
  "seatPolicies": {"0": "policyA", "1": "policyB", "2": "baseline", "3": "baseline"},
  "controlPolicy": "seededBaseline",
  "placements": [
    {"order": 1, "playerId": 0, "placementNumberForPlayer": 1, "settlementVertexId": 17, "roadEdgeId": 23},
    {"order": 2, "playerId": 1, "placementNumberForPlayer": 1, "settlementVertexId": 31, "roadEdgeId": 40}
  ],
  "boardAfterSetup": {"tiles": [], "settlements": [], "roads": []},
  "outcome": {"playerResults": [], "scores": [{"playerId": 0, "baseScore": 8, "victoryPointCards": 2, "finalScore": 10}], "thresholdWinnerId": 0, "totalTurns": 0, "completedTurns": 0, "finalTurnIncomplete": false, "decisions": 0}
}
```

The real file must contain all eight placements, populated board arrays, results and combined final scores for all four players, and the explicit threshold winner when there is one. The example shows only one score entry and placeholder counts. CSV summaries can be derived later; JSON keeps the ordered placements and board together. Serialize only after a valid move is applied; use an atomic write or temporary-file rename on completion so interrupted games are not mistaken for completed results. If desired, keep an explicitly marked partial file for failed games.

## 4. Proposed production changes

```text
src/main/java/core/PyTAG.java                         # register Catan; flat-list reset/step/mask/execute; strict index handling; setup-action description API
src/main/java/games/catan/CatanSetupObservation.java   # setup-focused versioned JSON (name provisional)
src/main/java/games/catan/CatanSetupActions.java       # stable combined settlement/road descriptions (name provisional)
src/main/java/games/catan/CatanExperimentRecorder.java # Java placement order, completed board snapshot, results and turns
src/test/java/core/PyTAGCatanSupportTest.java         # four-seat setup/step/terminal/index tests
src/test/java/games/catan/CatanExperimentRecorderTest.java # order, snapshot boundary, score and duration tests
src/test/java/games/catan/CatanSetupObservationTest.java # board/IDs/visibility tests
src/test/java/games/catan/CatanSetupActionsTest.java   # setup descriptor/action alignment tests
protocol/catan-setup-v1.md                              # observation and setup-action schema
python-agent/pyproject.toml
python-agent/src/catan_agent/controller.py              # PyTAG loop and per-seat policy/control dispatch; supply policy metadata to Java recorder
python-agent/src/catan_agent/algorithms/base.py         # pluggable first-settlement policy interface
python-agent/tests/test_controller.py                   # routing, first-vs-second placement, invalid indices
```

Prefer a small setup-specific PyTAG API rather than redesigning all tree-based games. Verify the external client version and use the local `target/TAG-pytag.jar`, not a downloaded release jar. Preserve existing tree behavior. Implementation may choose different filenames after checking Catan's board and action APIs; document the final stable schema. Do not implement a second Java/Python process bridge or alter Catan rules.

## 5. Completion criteria

- Four configured Python seats finish a game through PyTAG; first-settlement choices are made by the assigned per-seat policies and **only** those choices. Second placements and all later decisions use the same control policy, regardless of seat or experimental condition.
- Setup descriptors identify the combined settlement/road choices unambiguously, use stable board IDs, and align with the current mask and original TAG actions; tests cover changed action lists, invalid indices, snake-order setup, and terminal behavior.
- The observation supplies the setup information needed for placement, with tests ensuring no accidental future/random outcomes reach the research policy. Java writes a versioned, self-contained JSON record per completed game: actual seeds/policy identifiers, exactly eight ordered settlement-and-road actions, the populated board after placement 8, final results and combined scores (including victory-point cards) for four players, and ordinary-turn counts. Tests verify the 0,1,2,3,3,2,1,0 setup order, snapshot timing, score fields and final partial turn. Neither policies nor `Game.run()` listeners need access to this recorder.
- A seeded baseline can finish at least one game. Repeated runs with the same seed/configuration are tested for reproducibility. Fix PyTAG reset to choose and apply the episode seed **before** `game.reset(players, seed)`: current `PyTAG.reset()` calls `game.reset(players)` before generating/storing `lastSeed`, so that reported seed need not be the seed used to generate the board or initial deck. Test both initial and repeated resets, and document any separate Catan dice seed. Keep tests that verify the production feature in the repository (JUnit 4 for Java).
- No alpha-beta, MCTS, ML model, or Python simulation engine is implied by this framework. If search over TAG transitions becomes necessary, design a separate simulation interface or a validated Python model.

## 6. Experimental design cautions (not part of the initial framework implementation)

To measure *how much strategy after the first settlement matters*, varying only first-placement policies under one fixed downstream policy measures their effect **under that particular continuation**. It does not isolate the general value of later strategy. A stronger follow-up uses a factorial comparison: multiple first-placement policies × multiple downstream policies, with the second-placement policy explicitly controlled or varied. Use paired board/dice seeds and rotate policies through seat positions; compare results over many games, not a single win, because setup order, second placement, road orientation, opponent policies and stochastic dice can dominate the outcome. Avoid drawing causal conclusions from comparisons where those factors change together.
