# Python Catan Agent Framework — Initial Design Plan

## 1. Goal and design boundary

Build a framework that runs one TAG Catan game with up to four Python-controlled seats. The framework must make it possible to select a different Python algorithm for each seat at launch, while leaving the game rules and game loop in TAG.

The design follows the useful separation in `../PA-Connect4`:

- The Connect Four `Game` owns the board and turn loop, and asks the active player for a move.
- TAG's `core.Game` owns the Catan game loop. `CatanForwardModel` applies the rules and generates legal actions; the active player chooses one of them.
- Python supplies the decision policy; TAG remains the authority for state, legal actions, applying moves, and game completion.

**Integration choice is an explicit first step, not yet settled.** Before building a custom Java/Python process bridge, run a small feasibility spike on TAG's documented `core.PyTAG` + `players/python` interface. If it can support Catan and four Python-controlled seats without invasive changes, prefer it. If not, use the fallback `AbstractPlayer` adapter and persistent worker design described below.

This also applies to setup: whichever integration is chosen, TAG supplies the legal setup choices at each decision, including settlement/road decisions and player order. The Catan entry in `GameType` supports 3–4 players, so a four-seat game is valid.

## 2. What needs to be added and why

### Phase 0: PyTAG feasibility spike

Do this before adding the custom bridge files. TAG documents `core.PyTAG` and `players/python` as its Python-facing API, but current source inspection shows Catan is not registered in PyTAG's `FeatureExtractors`; `CatanStateFeatures` already exists, while `PyTAG.executeAction()` currently requires an `ITreeActionSpace` forward model and Catan's forward model does not implement that interface. PyTAG also advances through non-`PythonAgent` seats, so verify how the four Python-controlled seats and per-seat algorithm selection would work through its public Python interface.

The spike should answer these questions with a tiny Catan game, not build algorithms:

1. Can four seats be controlled by Python, with a separate algorithm instance/configuration for each `playerId`?
2. Can the interface expose the player-observable Catan state and every legal action, including setup and multi-step actions?
3. Can the Python-selected action be mapped back to the exact legal TAG action without adding a Catan action-tree implementation?
4. Does the existing Python client/API expose the required operations cleanly, or would making it work require a broad/invasive PyTAG change?

Prefer PyTAG if these pass with a focused extension. In that path, one Python-side game controller can keep four algorithm instances keyed by `playerId`, request a choice for the current seat, and submit its legal-action index to PyTAG. If they do not, use the custom `AbstractPlayer`/persistent-worker fallback in the rest of this plan. Do not implement both bridges.

**Decision rule:** use PyTAG if Catan observations and flat legal-action selection can be added without implementing a Catan action tree or duplicating Catan rules. Otherwise use the fallback. Record the spike result and selected path before adding production files.

### Java side — fallback design if PyTAG is not a good fit

1. **A game launcher** parses the seed, Python executable, and one algorithm specification per player; creates a four-player Catan game; constructs four adapters; and starts the game.
2. **A TAG player adapter per seat** implements `AbstractPlayer`. TAG calls it with the current player's observation and the legal actions. It orchestrates serialization, the Python request, and mapping the returned index back to the original TAG action.
3. **An observation serializer** maps the acting player's observation into a versioned, explicit JSON DTO. It describes all information visible to that player that the initial algorithms may need: phase/turn, board tiles, robber, buildings/roads, public player information, and that player's private information. It must not serialize unrestricted internal Java objects or expose hidden information.
4. **A legal-action serializer** describes each legal action with a stable list index, action type, and relevant parameters. The action index is the return value Python uses; Java applies the original action object from TAG's list.
5. **A persistent Python-process client** starts one Python worker per seat, exchanges one JSON request and response per decision over stdin/stdout, and shuts the worker down cleanly. Standard output is reserved for protocol messages; diagnostics go to standard error.

### Python side — fallback design if PyTAG is not a good fit

1. **A line-oriented worker** reads requests until shutdown, dispatches each request to that seat's selected algorithm, and writes one response per request. Workers stay alive for the game so algorithms can retain per-agent data and interpreter startup is not repeated every turn.
2. **A protocol module** validates/decodes requests and validates response shape. Python works with dictionaries/dataclasses, not Java objects.
3. **An algorithm interface and loader** define the one method an algorithm must implement and load the requested plugin by a command-line specification such as `catan_agent.algorithms.example:ExampleAlgorithm`. Adding an algorithm later means adding its module/class and selecting it at launch; the bridge and game runner do not need algorithm-specific branches.
4. **Protocol tests and documentation** make the boundary independently understandable and testable.

### Scope and explicit non-goals for the initial framework

- Do not change TAG's Catan rules, state, setup order, or action execution.
- Do not implement alpha-beta, MCTS, ML, or other decision algorithms in this plan. The algorithm interface is the injection point for that later work.
- Do not serialize Java's raw object graph. Serialize a versioned player observation and legal-action descriptions.
- Initial interface is decision-time observation plus legal actions. Search algorithms that need to simulate Catan transitions will need a later, explicit simulation interface (or their own Python model); that is not silently provided by this bridge.
- No GUI, tournament runner, training loop, or network service is required for the first version.
- Do not add the fallback process bridge before completing the PyTAG feasibility spike; choose one integration path.

## 3. Proposed file tree

Existing TAG files remain in place. The following tree is the **fallback implementation only**, to be added if the PyTAG spike fails the criteria above. The spike should first be a minimal experiment; after its result, select one path and update this tree before implementation. Do not alter Catan rules. The existing `players.python.PythonAgent` is a stub and is not a ready-made Catan adapter.

```text
TabletopGames/
├── docs/
│   └── python-catan-agent-plan.md                 # this plan
├── protocol/
│   └── catan-agent-v1.md                          # JSON request/response contract
├── src/main/java/players/python/catan/
│   ├── CatanPythonGame.java                       # CLI entry point / game composition
│   ├── CatanPythonPlayer.java                     # TAG AbstractPlayer adapter
│   ├── CatanPlayerConfig.java                     # one seat's algorithm/process config
│   ├── CatanObservationSerializer.java             # player observation -> JSON DTO
│   ├── CatanLegalActionSerializer.java             # legal TAG actions -> JSON descriptions
│   └── PythonAgentProcess.java                     # persistent worker process + JSON-lines I/O
├── src/test/java/players/python/catan/
│   ├── CatanObservationSerializerTest.java
│   ├── CatanLegalActionSerializerTest.java
│   └── PythonAgentProcessTest.java
└── python-agent/
    ├── pyproject.toml
    ├── src/catan_agent/
    │   ├── __init__.py
    │   ├── protocol.py                            # request/response decoding and validation
    │   ├── worker.py                              # persistent JSON-lines worker entry point
    │   └── algorithms/
    │       ├── __init__.py
    │       └── base.py                            # algorithm contract; no search algorithm
    └── tests/
        ├── test_protocol.py
        └── test_worker.py
```

`python-agent/algorithms/` contains only the interface in the fallback implementation. Actual algorithms are added there later as separate modules. For example, a future `ab.py` would define an `AlphaBetaAlgorithm`; a future `mcts.py` would define a `MCTSAlgorithm`. Those are not part of this framework-only phase.

### Alternative file changes if the PyTAG spike passes

Do not add the fallback tree in that case. The expected change is to extend the existing PyTAG integration rather than create a second Java player/process bridge:

```text
src/main/java/core/PyTAG.java                       # modify: register Catan and expose flat legal action IDs
src/test/java/core/PyTAGCatanSupportTest.java       # add: multi-seat reset/step/action round-trip regression test
python-agent/                                        # add: Python controller/client using the existing PyTAG API
```

`CatanStateFeatures` is an existing candidate for observations, but the spike must verify it exposes enough information for the agent; add a Catan JSON feature extractor only if vector observations are insufficient. The precise Python client file tree depends on the existing PyTAG client API and should be finalized from the spike. The PyTAG route uses one controller with a separate algorithm instance per player ID, rather than one Java-launched worker per seat.

## 4. Function responsibilities and proposed APIs — fallback path

These function APIs apply only if the PyTAG spike fails and the fallback is selected. If PyTAG is selected, define its smaller Catan-facing API after the spike rather than implementing a second interface.

Every function below has one job. Orchestrator functions should mainly call the smaller operations in order and route errors/results; they should not also serialize state, implement a search, or mutate the game.

### Java game launcher — `CatanPythonGame.java`

- `main(String[] args): void` — top-level composition only: parse configuration, create the game and players, run it, and ensure player processes are closed.
- `parseArgs(String[] args): RunConfig` — convert CLI tokens into configuration values; do not validate them here.
- `validateRunConfig(RunConfig config): void` — check there are exactly four algorithm specs and validate required executable/seed values.
- `createGame(RunConfig config): Game` — create a four-player game using `GameType.Catan` and the configured seed.
- `createPlayers(RunConfig config): List<AbstractPlayer>` — create exactly one `CatanPythonPlayer` per seat, with that seat's config.
- `runGame(Game game, List<AbstractPlayer> players, long seed): void` — reset the game with the four players and seed, then call TAG's game run loop. This function does not implement turns.
- `closePlayers(List<AbstractPlayer> players): void` — call the adapter shutdown operation for each player, even after an error.

Suggested CLI shape:

```text
java ... players.python.catan.CatanPythonGame \
  --python /path/to/python \
  --seed 42 \
  --algorithms catan_agent.algorithms.random:RandomAlgorithm,catan_agent.algorithms.ab:AlphaBetaAlgorithm,catan_agent.algorithms.mcts:MCTSAlgorithm,catan_agent.algorithms.random:RandomAlgorithm
```

The example names illustrate plugin selection only; those algorithm modules do not exist in the framework-only phase. A framework smoke test can use a temporary test worker or add a deliberately minimal baseline in a separate follow-up.

### Java seat configuration — `CatanPlayerConfig.java`

- `CatanPlayerConfig(int playerId, String algorithmSpec, String pythonExecutable, Path agentDirectory)` — hold immutable launch configuration for one seat; do not start a process here.
- `validate(): void` — validate required values and paths before game startup.
- `workerCommand(): List<String>` — construct an argument list for `ProcessBuilder` (not a shell command string), including worker module and algorithm spec.

### Java TAG adapter — `CatanPythonPlayer.java`

- `CatanPythonPlayer(CatanPlayerConfig config)` — initialize the `AbstractPlayer` base and retain configuration; do not start the process until initialization.
- `initializePlayer(AbstractGameState observation): void` — start the Python worker and send an initialization message if the protocol defines one. It must use the observation TAG supplies, not access the authoritative game.
- `_getAction(AbstractGameState observation, List<AbstractAction> legalActions): AbstractAction` — orchestration only: create the request, ask the process for a response, and resolve the returned index to the corresponding original legal action.
- `buildRequest(AbstractGameState observation, List<AbstractAction> legalActions): String` — call the two serializers and combine their output into one versioned request. It contains no field-by-field serialization logic.
- `validateActionIndex(int actionIndex, List<AbstractAction> legalActions): void` — reject negative or out-of-range indices.
- `resolveAction(int actionIndex, List<AbstractAction> legalActions): AbstractAction` — return the exact action object at the already-validated index; do not construct a move.
- `copy(): AbstractPlayer` — create a new adapter with equivalent configuration but a new, unstarted process; never share a process between player copies.
- `finalizePlayer(AbstractGameState observation): void` — request graceful shutdown and release process resources.
- `close(): void` — idempotent cleanup for launcher error handling; terminate the worker if graceful shutdown fails.

### Java observation serialization — `CatanObservationSerializer.java`

- `serialize(CatanGameState observation, int playerId): JSONObject` — compose a player observation by calling the focused section serializers below.
- `serializeGameStatus(CatanGameState observation): JSONObject` — encode phase, current player, round/turn information, dice result if visible, and terminal status.
- `serializeBoard(CatanGameState observation): JSONObject` — encode board tiles and their coordinates, types, number tokens, and robber position.
- `serializePieces(CatanGameState observation): JSONObject` — encode settlement/city owners and road owners using stable board identifiers.
- `serializePlayers(CatanGameState observation, int playerId): JSONArray` — encode public data for all players and private hand/card data only for `playerId`, respecting observation visibility.
- `serializeTrade(CatanGameState observation, int playerId): JSONObject` — encode any current offer and negotiation information visible to the acting player.

Each section serializer owns only its section. Add a field only when it is part of the documented protocol and available in the player observation.

### Java legal action serialization — `CatanLegalActionSerializer.java`

- `serialize(List<AbstractAction> legalActions): JSONArray` — preserve TAG list order and assign each action its zero-based return index.
- `serializeAction(int index, AbstractAction action): JSONObject` — encode the stable action type and delegate parameters to a type-specific encoder.
- `encodeBuildAction(AbstractAction action): JSONObject` — encode build-related action parameters.
- `encodeSetupAction(AbstractAction action): JSONObject` — encode setup settlement/road choices, including combined setup actions where configured.
- `encodeTradeAction(AbstractAction action): JSONObject` — encode bank/port/player trade parameters and trade responses.
- `encodeDevelopmentAction(AbstractAction action): JSONObject` — encode development-card actions and parameters.
- `encodeRobberAction(AbstractAction action): JSONObject` — encode robber movement, discard, and steal decisions.
- `encodeOtherAction(AbstractAction action): JSONObject` — encode end-turn and any explicitly supported remaining action types.

The serializers must cover every action type Catan can offer before the bridge is considered complete. Unknown action types should produce a clear error, not a lossy `toString()` representation. The JSON index—not the descriptive fields—is the authoritative response key.

### Java process client — `PythonAgentProcess.java`

- `start(): void` — start one worker process using `ProcessBuilder` and establish its input/output streams.
- `request(String requestJson): String` — write one JSON line, read exactly one response line, and return it; never print protocol data to stdout outside the protocol.
- `decodeResponse(String responseJson): int` — orchestration only: parse the JSON, validate its structure, then extract the index.
- `parseActionIndex(JSONObject response): int` — extract the action index from an already-parsed response.
- `validateResponse(JSONObject response): void` — check protocol version, response type, and required fields.
- `shutdown(): void` — send the protocol shutdown message, close streams, wait for exit, then forcibly terminate only if necessary.
- `isAlive(): boolean` — report worker liveness for diagnostics and recovery.

### Python protocol — `python-agent/src/catan_agent/protocol.py`

- `parse_request(line: str) -> AgentRequest` — parse one JSON request and reject malformed JSON.
- `validate_request(request: AgentRequest) -> None` — validate protocol version, player ID, observation shape, and legal-action indices.
- `encode_response(action_index: int) -> str` — encode one response as a single JSON line.
- `validate_action_index(action_index: int, legal_actions: list) -> None` — ensure the selected index is present in the request's legal-action list.

### Python algorithm contract — `algorithms/base.py`

- `class Algorithm` — common base/protocol for plugins.
- `choose_action(self, observation: dict, legal_actions: list[dict]) -> int` — the sole required decision method. It returns an index from the supplied legal actions. It does not update the game or emit protocol output.
- `reset(self, player_id: int, seed: int) -> None` — optional per-game initialization hook; default is no-op.
- `close(self) -> None` — optional cleanup hook; default is no-op.

Algorithm implementation, search logic, feature engineering, and learning belong in their own later modules—not in the worker or protocol code.

### Python worker — `python-agent/src/catan_agent/worker.py`

- `main() -> None` — process orchestration only: repeatedly read a line, dispatch it, write the result, and exit on shutdown.
- `read_message() -> str | None` — read one input line or return `None` at end-of-file.
- `dispatch_message(line: str, algorithm: Algorithm) -> str` — inspect the message type and route to the matching handler.
- `handle_decision(line: str, algorithm: Algorithm) -> str` — orchestration only: call the focused request-decoding, decision, and response-encoding helpers in order.
- `decode_decision_request(line: str) -> AgentRequest` — parse the JSON line and validate the request using `protocol.py`.
- `choose_action(request: AgentRequest, algorithm: Algorithm) -> int` — pass the request observation/actions to the plugin and return its selected index.
- `validate_selected_action(request: AgentRequest, action_index: int) -> None` — reject an index not in this request's legal-action list.
- `encode_action_response(action_index: int) -> str` — create the protocol response line.
- `load_algorithm(spec: str) -> Algorithm` — import the requested `module:Class`, instantiate it, and report import/constructor errors clearly on stderr.
- `write_message(line: str) -> None` — write exactly one protocol line and flush stdout.

## 5. Protocol contract — fallback path

Document the exact schema in `protocol/catan-agent-v1.md`. Each decision request should contain:

- `protocolVersion`;
- `type: "decision"`;
- `playerId`;
- `observation` (the complete information visible to this player, in explicit stable fields);
- `legalActions` (ordered records containing `index`, stable `type`, and action-specific `parameters`).

The response contains `protocolVersion`, `type: "action"`, and `actionIndex`. Java validates the index and maps it back to the exact action instance it supplied. Do not use action labels as executable instructions.

The protocol should specify stable coordinate/vertex/edge identifiers, how absent values are represented, and visibility rules for hidden information. Keep the version field from the first implementation so breaking changes can be detected.

## 6. Turn flow and single-responsibility sequence — fallback path

For each TAG decision, the adapter should follow this flow:

```text
CatanPythonPlayer._getAction(observation, legalActions)
  -> buildRequest(observation, legalActions)
       -> CatanObservationSerializer.serialize(...)
       -> CatanLegalActionSerializer.serialize(...)
  -> PythonAgentProcess.request(requestJson)
       -> worker parses request
       -> selected Algorithm.choose_action(observation, legalActions)
       -> worker returns actionIndex
  -> PythonAgentProcess.decodeResponse(responseJson)
       -> validateResponse(response)
       -> parseActionIndex(response)
  -> validateActionIndex(actionIndex, legalActions)
  -> resolveAction(actionIndex, legalActions)
  -> return original TAG action to core.Game
```

`core.Game` applies the action through TAG's forward model and then asks whoever TAG says acts next. The same flow handles setup, ordinary turns, and intermediate decisions such as discarding or choosing a road after a settlement.

## 7. Testing and completion criteria

### PyTAG feasibility spike exit criteria

The spike is complete when the four questions in Phase 0 are answered, a tiny test confirms Catan setup and normal decisions can be stepped through, and the chosen integration path (PyTAG or fallback) is recorded. Do not start both implementations.

### Fallback framework completion criteria

If the fallback is selected, framework work is complete when:

1. The launcher can start a four-seat Catan game with four configured algorithm specs and a reproducible seed.
2. Four adapters start four isolated, persistent Python workers; each receives only its own player observation.
3. Setup and normal-turn decisions both use the same request/response protocol.
4. Every Catan legal-action class that can occur is encoded, including multi-stage decisions.
5. A valid returned index yields the exact supplied TAG action; malformed JSON, worker failure, and out-of-range indices fail clearly without applying an invalid action.
6. Java serializer tests verify representative visible/hidden fields and action encoding; Python tests verify protocol validation and worker dispatch.
7. A smoke-test agent can complete a game. If no algorithm is included in this framework phase, use a test-only worker fixture or add a separately scoped minimal baseline solely for integration testing.
8. The framework contains no alpha-beta/MCTS/ML implementation; new algorithms can be added as Python plugins and selected at launch without modifying the Java game loop or adapter.

If PyTAG is selected, substitute equivalent tests for Catan observation generation, legal-action ID round trips, four-player turn progression, and algorithm routing by player ID.

## 8. Known follow-up decision: search simulation

The initial decision interface passes observations and legal actions to Python, which is enough for direct action scoring or an algorithm that maintains its own model. It does **not** automatically give Python a general way to clone TAG state and apply hypothetical actions. Before implementing alpha-beta or MCTS over actual Catan transitions, choose one of these explicitly:

1. extend the selected integration with a simulation API (state snapshot + apply action + next legal actions), or
2. implement and validate a Python Catan transition model.

Do not smuggle simulation into the observation serializer or turn adapter. Keep it as a separately designed capability so simple policies remain easy to run and test.
