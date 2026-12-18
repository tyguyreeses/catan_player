# Multiplayer MCTS for the first Catan settlement-and-road decision

## Purpose and current boundary

This design is implemented as the opt-in `mcts` policy in `python-agent/src/catan_agent/algorithms/setup.py`. It builds on `docs/python-catan-setup-search-plan.md`, the PyTAG setup branch API in `src/main/java/games/catan/CatanSetupSearch.java`, the Python features/evaluator in `python-agent/src/catan_agent/algorithms/setup.py`, and `protocol/catan-setup-search-v2.md`. The earlier general search plan describes the historical pre-evaluator state; the evaluator now exists.

At a seat's **first** setup decision, choose one TAG-legal `PlaceSettlementWithRoad` action (settlement **and** road). Search is entirely hypothetical until one root action is selected. No simulated move is applied to the live game or recorded as an actual placement. Stop each hypothetical game after placement eight, score the completed public board, and then apply only the chosen **live root action** via the existing controller.

The real order is `0,1,2,3,3,2,1,0`. Search starts from the live board *as it exists at that decision*, not from an empty board each time:

| Root seat's first decision | Remaining hypothetical setup order, including root choice |
| --- | --- |
| 0 | `0,1,2,3,3,2,1,0` |
| 1 | `1,2,3,3,2,1,0` |
| 2 | `2,3,3,2,1,0` |
| 3 | `3,3,2,1,0` |

After a real action, discard that seat's entire tree. The next first-placement seat starts a new search from the **actual** resulting board; it does not reuse the previous search's predicted path. `CatanSetupSearch` already copies that current board, retains the first-vertex IDs of previously placed seats, and invalidates handles when the live game steps. The existing `controller.choose_action` routes only each seat's first placement to its experimental policy. Preserve that routing and the shared *real-game* control for all second placements and later play.

## Utility and when it is computed

For a completed eight-placement setup node, compute `features = extract_setup_features(node)` and `utilities = WeightedSetupEvaluator().evaluate_setup(features)` once. These are estimates of **setup quality**, not win/loss values or probabilities of winning. `positionScore(p)` includes both settlements' pips and resource coverage, a first-settlement pip preference/shortfall penalty, and road and surviving expansion prospects. `utility(p) = positionScore(p) - OPPONENT_PENALTY * max(positionScore(other seats))`. Keep the first-pip targets **soft**: seat 0 targets 10, seats 1–3 target nine; no minimum for anyone's second placement. Edit all score weights in the uppercase constants at the top of `algorithms/setup.py`.

**Expansion prospects and blocked-road bonuses/penalties are terminal-only.** Many attractive spots disappear during the snake draft. Before using the scorer in MCTS, require `terminalSetup == true` and exactly two settlements per seat at the feature/evaluation boundary; fail on earlier nodes. The current `extract_setup_features` is intended for leaves but does *not* yet enforce this. The TAG clone may roll dice on placement eight: never expose/use its resulting roll, private data, or RNG in the score.

Intermediate actions may be ranked using cheap **provisional** public features (adjacent pips, resource fit with already visible settlements, road endpoints). These are for ordering/rollout choices **only**, not rewards to be summed into the terminal utility. In particular, do not score future expansion prematurely or double-count the first placement's pips at each search depth.

## Multi-player UCT (one tree per live first-placement decision)

Use a four-component return vector. Tree nodes retain their branch handle, actor from `node["playerId"]`, legal actions local to that handle, unexpanded actions, child links, visit count, and accumulated (or mean) utilities for **all four** seats. The node's actor comes from TAG, not `depth % 4`: seat 3 acts twice in succession. For a completed setup node, there is no next actor.

Each simulation:

1. **Selection:** follow expanded children using a UCT rule based on the *current actor's* mean utility, e.g. `meanUtility(child, actor) + C * sqrt(log(visits(parent))/visits(child))`. Give unvisited actions an explicit exploration path. Utility magnitude and `C` must be compatible (fixed normalization or tuning); do not silently treat scores as `[0,1]` win rates.
2. **Expansion:** choose an unexpanded TAG-legal **node-local** settlement-and-road action, call `SetupSimulator.branch`, and add its child. A fixed seed and canonical action tie-break make equivalent runs reproducible. Do not transfer a child action index to another node.
3. **Completion/rollout:** from that child to placement eight, choose each seat's action with a **fast self-interested policy** based on current public, provisional placement features; the rollout actor optimizes its *own* provisional position. Include the target's hypothetical second placement. Seed any controlled exploration independently of real-game control RNG. Do **not** claim greedy rollouts are globally optimal. Explore stronger rollout lookahead only after measuring branch cost.
4. **Leaf evaluation and backup:** evaluate the completed setup once and add each of the four utility components to every tree node traversed in the simulation. On a later visit, whichever seat owns a node uses **its own** accumulated component in selection. This is not a root-only minimizer, a zero-sum reward, or ordinary two-player alpha–beta.

Require a budget sufficient to complete **at least one rollout for every legal root action**, or explicitly enable and report a root-truncation approximation; a smaller budget must not silently privilege early list indices. At the root, choose the most-visited legal action after the budget; resolve ties by the root action index. Report the root visit counts and mean root-seat utilities for diagnostics. All actions still use TAG's legal list; compare the chosen root action's canonical `(settlementVertexId, roadEdgeId)` against the live descriptors and validate its current mask immediately before `step(index)`. Keep every root action eligible initially; any later candidate truncation or progressive widening must be reported as an approximation and preserve *road* alternatives, not just settlement vertices.

### Resource budgets and disposable rollout nodes

The Java service caps **retained** branch states at 2,048 and exposes `releaseCatanSetupSearchNode` for temporary rollout states without invalidating retained tree ancestors. Python caps retained tree nodes (default 1,800) and total transitions (default 12,000), closes the service on exit, and reports a deterministic public-greedy legal fallback if root coverage cannot be completed. Node handles are not reused; the 2,048 limit applies to live nodes, not handle IDs. A fresh-JAR seat-0 check with 144 root actions and 144 rollouts took about 3.6 seconds and 1,152 transitions on one development machine; benchmark other seats/seeds and larger budgets before comparing experiments.

## Opponent-model contract

In hypothetical decisions every acting seat, including an opponent or the target's second turn, tries to maximize **that acting seat's own** utility; the small opponent penalty is already part of that utility. UCT models this in the tree; the rollout policy approximates it cheaply. This is a *self-interested strong-play assumption*, not a claim that random real opponents will behave optimally or that finite-budget MCTS finds perfect play.

**Deliberate mismatch to record:** the real experiment currently sends *all second placements* to a seeded shared control, which can choose randomly. Hypothetical second placements in the proposed search model instead assume strong self-interested choices. Do not silently change the real control to match the simulation; record `searchOpponentModel` and `realControlPolicy` separately in per-game metadata. If predictive accuracy matters, compare this strong-opponent model with a separate simulation model that matches the real control, while keeping the target's actual first-action intervention identical.

## Integration and verification plan

- `MCTSFirstPlacementPolicy.choose(observation, choices) -> live_index` is opt-in with `--policies mcts random random random`. CLI settings: `--mcts-simulations`, `--mcts-transitions`, `--mcts-exploration`, `--mcts-rollout` (`greedy` or `epsilon-greedy`). Inject its Java simulator handle through a narrow policy adapter; keep existing `random`/`production` choices and records unchanged. Configure per-seat simulation budget, exploration constant, rollout model, and seed; log version, inputs and search diagnostics in metadata (do not put future board/result fields in policy observations).
- Enforce completed-setup-only leaf scoring, first-vertex metadata, road geometry, root/live index consistency, node cleanup, and seeded deterministic ties. If the root cannot complete any rollout, use a named, deterministic *legal* fallback and record why. Never read hidden cards, deck order, post-eighth dice or actual future placements.
- Python unit tests on a tiny scripted tree: root prefers the better **completed** leaf even if its immediate pips are lower; opponents select according to **their** utility rather than seat 0's; two consecutive seat-3 moves; four-seat vector backup; seat-1 root order includes already placed seat 0; road alternatives stay distinct; expansion counts only at leaves; reproducible fixed-seed tie/budget behavior. Targeted JUnit 4 tests for handle release/isolation and the complete leaf snapshot. Do not run the full Java suite during development.
- Benchmark root action counts, transitions and elapsed time per decision by seat and seed. Start with a fixed budget that covers every legal root action at least once; add ordering/progressive widening only if measured cost warrants it. Compare resulting live records across seats and seeds under the *same* real control. The research record's final score/game result is for **evaluation after the game**, not for MCTS leaf scoring.
