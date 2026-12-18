# Catan opening-placement experiment with a shared high-budget MCTS continuation

## Objective

Measure whether the opening placement policy gives a player an advantage when every player uses the same high-budget MCTS policy after setup. The tested difference is how the starting settlements and roads were chosen, not which agent plays the main game.

The intended assignment is two players using the research opening-placement algorithm and one player choosing randomly. Confirm the number of seats before implementation: that assignment describes a three-player game, while the current Python Catan experiment is hard-coded for four seats. If retaining four players, explicitly specify the fourth player's setup policy instead of silently adding one.

## Current implementation and relevant docs

- `python-agent/src/catan_agent/controller.py` currently supports four Python-controlled seats. `random` and `production` choose each seat's **first** setup action; `Control` handles each second setup action and all later actions. That continuation is a seeded build-biased baseline, not MCTS.
- The Python experiment recorder and setup action/observation APIs are already present in `src/main/java/core/PyTAG.java`, `src/main/java/games/catan/CatanExperimentRecorder.java`, and `protocol/catan-setup-v1.md`.
- `json/players/gameSpecific/Catan/Catan_HiBudget.json` is the existing high-budget MCTS profile (400 ms budget). The profile is valid after the `UCB_Tuned` spelling correction.
- `docs/python-catan-agent-plan.md` and `docs/python-catan-setup-search-plan.md` describe the existing Python experiment and setup-search work. This document focuses on the new continuation-policy comparison; it does not replace those design records.

## Decisions required before coding

1. **Player count:** Use three seats to match “two algorithmic openers and one random opener,” or retain four and define the fourth seat's opening policy. Generalizing the current four-seat controller/recorder to three seats is part of the work if choosing three.
2. **What counts as an opening placement:** The current controller gives the opening policy only the first `PlaceSettlementWithRoad` decision per seat; the second setup placement is controlled separately. Decide whether this experiment tests the first placement only or the complete two-settlement-and-road layout. Do not describe a first-placement-only experiment as testing the full layout.
3. **Opening comparison:** Define whether the two algorithmic seats use the algorithm at every tested placement, and whether one of their resulting layouts is to be called “suboptimal.” Record the policy and placement quality explicitly; do not infer the label from the final game result.
4. **MCTS configuration:** Use one identical high-budget profile for every seat after setup. Record the profile path/version, 400 ms budget, seed, and any other relevant parameters in experiment metadata. Decide whether to retain MCTS tree reuse or reset search state between decisions/games; all seats must follow the same rule.

## Proposed behavior

For each seat, route decisions by Catan phase:

| Phase / decision | Policy |
|---|---|
| Tested opening placement(s) during `Setup` | That seat's assigned opening policy (research algorithm or seeded random) |
| Any other setup decisions | One explicitly specified common setup policy, identical across conditions |
| All decisions after setup | High-budget MCTS with the same configuration for every seat |

Catan's phase is `Setup` until all setup placements have been made; after that it can move through `Trade`, `Build`, `Robber`, `Discard`, and `Steal`. The MCTS route must therefore be selected by “setup is over,” not by assuming every non-`Setup` action is a normal build action. It must handle the entire rest of the game and return an action from the current TAG legal-action list.

## Integration work

### 1. Preserve the opening-policy and recording boundary

- Continue using TAG's forward model and current legal actions as the authority for setup decisions.
- Keep the current placement action identity (`settlementVertexId`, `roadEdgeId`) and ordered setup record. If the player count or placement scope changes, update the record contract compatibly or introduce a documented schema version.
- Extend experiment metadata to identify, per seat, the opening policy, its seed/configuration, the continuation policy, and the continuation MCTS configuration.
- Give every run a unique output path and preserve the actual game/dice seeds in the record.

### 2. Add MCTS continuation without changing setup behavior

The current Python controller owns every action because all seats are `PythonAgent`s. It cannot simply name a Java MCTS JSON profile as the post-setup policy. Before implementing, compare two integration options and select one:

- **PyTAG-backed MCTS chooser (likely least disruptive):** expose a Java API that owns one configured MCTS player per seat and asks the active seat's MCTS instance for an action on the current Catan state after setup. Return a stable identity or validate/map the result against the current legal list before execution. Keep the Python controller responsible for setup decisions and recording.
- **Phase-switching Java player:** create a player that delegates setup decisions to the opening policy and uses an MCTS player afterward. This fits the normal Java game loop, but requires a clean bridge to the existing Python placement algorithm if that algorithm remains Python-based.

Do not run MCTS on a copied or stale state and then apply an action index to the live action list. Validate that the selected action is legal in the live state. Keep each seat's MCTS RNG/state independent, and ensure any tree reuse cannot leak information between seats or games.

### 3. Make seat count/configuration explicit

- Generalize controller arrays, policy validation, recorder metadata, and tests if the experiment uses three players. Preserve four-player behavior in the existing protocol unless a schema/API change is intentional.
- Check Catan's minimum/maximum player constraints and the actual `nPlayers` passed to `MultiAgentPyTAG`.
- Ensure the shared setup policy for non-tested setup choices does not vary by experimental condition.

## Experimental protocol

1. Define the seat roles and tested placement scope before running games.
2. For each game seed, run the selected setup condition with identical high-budget MCTS continuation for every seat.
3. Rotate the opening-policy assignments through seats and use matched game seeds where possible, so the setup-order and board-generation effects are not permanently tied to one policy.
4. Run enough independent seeds to estimate the effect; treat a small pilot as a smoke test, not a conclusion.
5. Compare win rate as the primary outcome, and also report final score including victory-point cards, ordinal placement, and the opening-layout features/quality score. Keep one result row per game and report uncertainty across seeds.
6. If later testing whether continuation strategy matters, reuse the same opening placements/seeds and vary only the continuation policy in a separate crossed experiment (for example, common Random continuation versus common high-MCTS continuation). Do not mix that question into this opening-placement test.

## Tests and acceptance criteria

- Unit-test policy routing: tested opening decisions use the assigned opening policy; the common setup decisions use the documented setup policy; every decision after setup uses high-budget MCTS for the acting seat.
- Test both three- and four-player routing if both are supported, including Catan's snake-order setup and all legal setup decisions covered by the experiment.
- Assert that the MCTS-selected action maps to a currently legal TAG action; cover empty/invalid/stale results and transitions through robber, discard, and trade decisions.
- Verify independent per-seat seeds/state, reproducible runs with fixed seeds, and no MCTS-state reuse across games unless explicitly configured.
- Verify the completed record contains all actual placements, policy assignments/configuration, player count, seeds, correct final scores, and the threshold winner.
- Run a small integration smoke test where all seats complete setup and a full game with MCTS continuation. Then run a multi-seed pilot and inspect the per-game records before scaling the experiment.

## Out of scope

- Changing Catan's rules or its legal actions.
- Replacing or claiming to validate the placement algorithm's definition of “optimal.”
- Comparing low-budget MCTS with high-budget MCTS in this experiment; all continuation players use the same high-budget policy.
- Claiming that high-budget MCTS removes all strategic or stochastic variation. It standardizes the continuation policy; it does not make games deterministic.
