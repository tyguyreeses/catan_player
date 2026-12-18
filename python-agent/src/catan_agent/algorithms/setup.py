"""Public-board opening features, editable setup scores, and TAG-backed branches."""
from collections import Counter
from dataclasses import dataclass, field
import math
import random
import time
from typing import Protocol

PIPS = {2: 1, 3: 2, 4: 3, 5: 4, 6: 5, 8: 5, 9: 4, 10: 3, 11: 2, 12: 1}
RESOURCES = {"HILLS": "BRICK", "FOREST": "LUMBER", "MOUNTAINS": "ORE",
             "FIELDS": "GRAIN", "PASTURE": "WOOL"}

# All tunable scoring values live here. These are research starting values.
FIRST_SETTLEMENT_TARGET_PIPS_SEAT_0 = 10
FIRST_SETTLEMENT_TARGET_PIPS_LATER_SEATS = 9
FIRST_SETTLEMENT_SHORTFALL_PENALTY_SEAT_0 = 20.0  # per pip below target; not a guarantee
FIRST_SETTLEMENT_SHORTFALL_PENALTY_LATER_SEATS = 6.0
TOTAL_PIP_WEIGHT = 5.0  # both settlements; production should dominate small coverage/road bonuses
FIRST_SETTLEMENT_PIP_WEIGHT = 2.0
ALL_FIVE_BONUS = 10.0
ORE_GRAIN_WOOL_BONUS = 8.0
BRICK_LUMBER_BONUS = 7.0
ONLY_LUMBER_GRAIN_WOOL_PENALTY = -6.0
EXPANSION_SPOT_LIMIT = 2
EXPANSION_BASE_WEIGHT = 0.25
EXPANSION_ALL_FIVE_BOOST = 0.15
EXPANSION_BRICK_LUMBER_BOOST = 0.25
ROAD_OPEN_BONUS = 0.5  # per owned setup road with at least one reachable prospect
ROAD_BLOCKED_PENALTY = -1.0  # per road with no prospect one extension away
OPPONENT_PENALTY = 0.35
ROOT_PIP_PRIOR_WEIGHT = 0.03  # selection-only, decays with visits; never added to leaf utility


def extract_candidate_features(observation: dict, choice: dict) -> dict:
    """One legal combined settlement/road action; no score and no invented legal moves."""
    board = observation["board"]
    vertex = choice["settlementVertexId"]
    edge = choice["roadEdgeId"]
    tiles = {(t["q"], t["r"]): t for t in board["tiles"] if vertex in t["vertexIds"]}
    counts, pips = Counter(), Counter()
    for tile in tiles.values():
        resource = RESOURCES.get(tile["type"])
        if resource:
            counts[resource] += 1
            pips[resource] += PIPS.get(tile["number"], 0)
    roads = {r["id"]: r for r in board["roads"]}
    vertices = {v["id"]: v for v in board["vertices"]}
    if edge not in roads or vertex not in vertices:
        raise ValueError("Action references a missing board vertex or road")
    road = roads[edge]
    endpoints = road.get("endpointVertexIds")
    if endpoints is not None and (len(endpoints) != 2 or vertex not in endpoints):
        raise ValueError("Road must meet the chosen settlement")
    return {"settlementVertexId": vertex, "roadEdgeId": edge,
            "roadEndpointVertexIds": endpoints,
            "roadOwner": road["owner"], "port": vertices[vertex]["port"],
            "resourceCounts": dict(counts), "resourcePips": dict(pips),
            "distinctResources": len(counts), "totalPips": sum(pips.values()),
            "adjacentTileCount": len(tiles)}


def _road_expansion(board: dict, player: int) -> tuple[list[int], int, int]:
    """Return best spot pips and counts of open/blocked owned roads.

    'Blocked' means no viable public geometric prospect after one additional road,
    not that all future expansion is impossible. Future resources are not predicted.
    """
    vertices = {v["id"]: v for v in board["vertices"]}
    links = {vertex: [] for vertex in vertices}
    for road in board["roads"]:
        ends = road.get("endpointVertexIds")
        if ends is None or len(ends) != 2:
            raise ValueError("Search scoring requires v2 road endpoints")
        a, b = ends
        links[a].append((b, road))
        links[b].append((a, road))
    tiles_by_vertex = {}
    for tile in board["tiles"]:
        for vertex in set(tile["vertexIds"]):
            if vertex >= 0:
                tiles_by_vertex.setdefault(vertex, []).append(tile)
    prospects = {}
    open_roads = blocked_roads = 0
    for road in board["roads"]:
        if road["owner"] != player:
            continue
        road_prospects = {}
        a, b = road["endpointVertexIds"]
        for origin, far in ((a, b), (b, a)):
            if vertices[origin]["owner"] != player or vertices[far]["owner"] != -1:
                continue
            for candidate, extension in links[far]:
                if extension["owner"] != -1 or vertices[candidate]["owner"] != -1:
                    continue
                # Catan distance rule: no occupied immediately neighboring vertex.
                if any(vertices[neighbor]["owner"] != -1 for neighbor, _ in links[candidate]):
                    continue
                pips = sum(PIPS.get(tile["number"], 0) for tile in tiles_by_vertex.get(candidate, [])
                           if tile["type"] in RESOURCES)
                if pips:
                    road_prospects[candidate] = pips
        if road_prospects:
            open_roads += 1
            prospects.update(road_prospects)  # Deduplicate paths to the same spot.
        else:
            blocked_roads += 1
    return sorted(prospects.values(), reverse=True)[:EXPANSION_SPOT_LIMIT], open_roads, blocked_roads


def _expansion_spots(board: dict, player: int) -> list[int]:
    return _road_expansion(board, player)[0]


def extract_setup_features(observation: dict) -> dict:
    """Features for all owners at a completed setup. Repeated hexes count per settlement.

    The board identifies owned roads but does not retain which of multiple adjacent roads was
    paired with a particular settlement in its original action; use roadEdgeIds for all roads.
    """
    if observation.get("terminalSetup") is not True:
        raise ValueError("Setup scoring requires a completed eight-placement board")
    board = observation["board"]
    if any(sum(v["owner"] == player for v in board["vertices"]) != 2 for player in range(4)):
        raise ValueError("Setup scoring requires exactly two settlements per seat")
    if set(observation.get("firstSettlementVertexIds", {})) != {str(p) for p in range(4)}:
        raise ValueError("Setup scoring requires all first-placement identities")
    roads = board["roads"]
    result = {}
    for player in range(4):
        settlements = [v for v in board["vertices"] if v["owner"] == player]
        owned_roads = [r for r in roads if r["owner"] == player]
        candidates = []
        for vertex in settlements:
            # Extract settlement features with a real adjacent road if present.
            adjacent = [r for r in owned_roads if vertex["id"] in r.get("endpointVertexIds", [])]
            if not adjacent:
                raise ValueError("Each setup settlement requires an owned adjacent road with endpoints")
            feature = extract_candidate_features(observation, {
                "settlementVertexId": vertex["id"], "roadEdgeId": adjacent[0]["id"]})
            feature["adjacentOwnedRoadEdgeIds"] = [r["id"] for r in adjacent]
            candidates.append(feature)
        counts, pips = Counter(), Counter()
        for feature in candidates:
            counts.update(feature["resourceCounts"])
            pips.update(feature["resourcePips"])
        first_id = observation.get("firstSettlementVertexIds", {}).get(str(player))
        first = next((f for f in candidates if f["settlementVertexId"] == first_id), None)
        spots, open_roads, blocked_roads = _road_expansion(board, player)
        result[player] = {"settlements": candidates, "roadEdgeIds": [r["id"] for r in owned_roads],
                          "resourceCounts": dict(counts), "resourcePips": dict(pips),
                          "distinctResources": len(counts), "totalPips": sum(pips.values()),
                          "firstSettlementPips": None if first is None else first["totalPips"],
                          "expansionSpotPips": spots, "openRoads": open_roads,
                          "blockedRoads": blocked_roads}
    return result


class WeightedSetupEvaluator:
    """Four-seat setup utility. Edit only the constants at the top to tune weights."""

    def position_scores(self, features: dict) -> dict[int, float]:
        if set(features) != set(range(4)):
            raise ValueError("Scoring requires features for four seats")
        scores = {}
        for player, f in features.items():
            first_pips = f["firstSettlementPips"]
            if first_pips is None:
                raise ValueError("Missing first-placement identity for seat " + str(player))
            coverage = {resource for resource, pips in f["resourcePips"].items() if pips > 0}
            all_five = coverage == set(RESOURCES.values())
            brick_lumber = {"BRICK", "LUMBER"} <= coverage
            if all_five:
                bonus = ALL_FIVE_BONUS
            elif {"ORE", "GRAIN", "WOOL"} <= coverage:
                bonus = ORE_GRAIN_WOOL_BONUS
            elif brick_lumber:
                bonus = BRICK_LUMBER_BONUS
            elif coverage == {"LUMBER", "GRAIN", "WOOL"}:
                bonus = ONLY_LUMBER_GRAIN_WOOL_PENALTY
            else:
                bonus = 0.0
            expansion_weight = (EXPANSION_BASE_WEIGHT
                                + (EXPANSION_ALL_FIVE_BOOST if all_five else 0)
                                + (EXPANSION_BRICK_LUMBER_BOOST if brick_lumber else 0))
            target = (FIRST_SETTLEMENT_TARGET_PIPS_SEAT_0 if player == 0
                      else FIRST_SETTLEMENT_TARGET_PIPS_LATER_SEATS)
            shortfall_weight = (FIRST_SETTLEMENT_SHORTFALL_PENALTY_SEAT_0 if player == 0
                                else FIRST_SETTLEMENT_SHORTFALL_PENALTY_LATER_SEATS)
            scores[player] = (TOTAL_PIP_WEIGHT * f["totalPips"]
                              + FIRST_SETTLEMENT_PIP_WEIGHT * first_pips
                              - shortfall_weight * max(0, target - first_pips)
                              + bonus + expansion_weight * sum(f["expansionSpotPips"])
                              + ROAD_OPEN_BONUS * f["openRoads"]
                              + ROAD_BLOCKED_PENALTY * f["blockedRoads"])
        return scores

    def evaluate_setup(self, features: dict) -> dict[int, float]:
        scores = self.position_scores(features)
        return {player: score - OPPONENT_PENALTY * max(
            other for opponent, other in scores.items() if opponent != player)
                for player, score in scores.items()}


@dataclass(frozen=True)
class SearchConfig:
    target_seat: int
    seed: int
    node_budget: int
    depth: int
    iterations: int
    opponent_model: str  # Must be defined by the future search implementation.

    def __post_init__(self):
        if not 0 <= self.target_seat < 4 or self.node_budget < 1 or self.depth < 0 or self.iterations < 0:
            raise ValueError("Invalid setup search configuration")


class SearchPolicy(Protocol):
    def choose(self, observation: dict, choices: list[dict]) -> int: ...


class SetupEvaluator(Protocol):
    def evaluate_setup(self, features: dict) -> dict[int, float]: ...


class UnconfiguredEvaluator:
    def evaluate_setup(self, features: dict) -> dict[int, float]:
        raise NotImplementedError("Define four-seat setup utilities before running search")


class SetupSimulator:
    """Node indices are local; use as a context manager to release Java states."""
    def __init__(self, java_env):
        self.java_env = java_env

    def __enter__(self):
        import json
        try:
            self.root = json.loads(str(self.java_env.startCatanSetupSearch()))
        except BaseException:
            self.java_env.closeCatanSetupSearch()
            raise
        return self

    def branch(self, node: dict, index: int) -> dict:
        import json
        if type(index) is not int or index not in [c["index"] for c in node["choices"]]:
            raise ValueError("Index is not legal at this search node")
        handle = self.java_env.branchCatanSetupSearch(node["handle"], index)
        return json.loads(str(self.java_env.getCatanSetupSearchNodeJson(handle)))

    def release(self, node: dict):
        self.java_env.releaseCatanSetupSearchNode(node["handle"])

    def __exit__(self, *_):
        self.java_env.closeCatanSetupSearch()


@dataclass
class _TreeNode:
    observation: dict
    visits: int = 0
    totals: list[float] = field(default_factory=lambda: [0.0] * 4)
    children: dict = field(default_factory=dict)


class MCTSSetupPlacementPolicy:
    """Fresh four-seat, acting-seat UCT from either live setup placement.

    `simulator_factory` supplies a context-managed SetupSimulator; no search node is
    ever played on the live board. Greedy rollouts are an approximation to strong,
    self-interested placement, not a model of the real shared control policy.
    """
    VERSION = "setup-multiplayer-uct-v4"

    def __init__(self, simulator_factory, seat: int, seed: int, simulations: int = 256,
                 transitions: int = 12000, exploration: float = 0.25,
                 rollout_model: str = "greedy", evaluator=None, retained_limit: int = 1800):
        if (not 0 <= seat < 4 or simulations < 1 or transitions < 1
                or not 2 <= retained_limit <= 2040):
            raise ValueError("Invalid MCTS search budget or seat")
        if not math.isfinite(exploration) or exploration < 0 or rollout_model not in ("greedy", "epsilon-greedy"):
            raise ValueError("Invalid exploration or rollout model")
        self.simulator_factory, self.seat, self.seed = simulator_factory, seat, seed
        self.simulations, self.transitions = simulations, transitions
        self.exploration, self.rollout_model = exploration, rollout_model
        self.evaluator = evaluator if evaluator is not None else WeightedSetupEvaluator()
        self.retained_limit = retained_limit
        self.diagnostics = None
        self.rng = random.Random(seed)

    @staticmethod
    def _key(choice):
        return choice["settlementVertexId"], choice["roadEdgeId"]

    def _rank(self, observation, choice):
        f = extract_candidate_features(observation, choice)
        actor = observation["playerId"]
        owned = {v["id"] for v in observation["board"]["vertices"] if v["owner"] == actor}
        existing = set()
        for tile in observation["board"]["tiles"]:
            if owned.intersection(tile["vertexIds"]):
                resource = RESOURCES.get(tile["type"])
                if resource:
                    existing.add(resource)
        new = set(f["resourcePips"]) - existing
        road_end = next((v for v in f["roadEndpointVertexIds"] or []
                         if v != choice["settlementVertexId"]), None)
        open_road = any(v["id"] == road_end and v["owner"] == -1
                        for v in observation["board"]["vertices"])
        return f["totalPips"] + 1.5 * len(new) + 0.25 * open_road

    def _rollout_choice(self, node):
        choices = node["choices"]
        if self.rollout_model == "epsilon-greedy" and self.rng.random() < 0.1:
            return self.rng.choice(choices)["index"]
        return min(choices, key=lambda c: (-self._rank(node, c), c["index"]))["index"]

    def _fallback(self, root):
        # Fallback must remain deterministic even with stochastic rollout exploration.
        return min(root["choices"], key=lambda c: (-self._rank(root, c), c["index"]))["index"]

    def _select(self, tree, root_pips=None):
        actor = tree.observation["playerId"]
        return max(sorted(tree.children), key=lambda index: (
            tree.children[index].totals[actor] / tree.children[index].visits / 100.0
            + self.exploration * math.sqrt(math.log(max(tree.visits, 1)) /
                                           tree.children[index].visits)
            + (ROOT_PIP_PRIOR_WEIGHT * root_pips[index] / (tree.children[index].visits + 1)
               if root_pips is not None else 0), -index))

    def choose(self, observation: dict, choices: list[dict]) -> int:
        started = time.monotonic()
        used = completed = retained = 0
        reason = None
        with self.simulator_factory() as sim:
            root = sim.root
            owned = sum(v["owner"] == self.seat for v in root["board"]["vertices"])
            if (root["terminalSetup"] or root["playerId"] != self.seat or owned > 1
                    or (str(self.seat) in root["firstSettlementVertexIds"]) != (owned == 1)):
                raise ValueError("MCTS root must be this seat's next setup decision")
            if [(c["index"], self._key(c)) for c in root["choices"]] != [
                    (c["index"], self._key(c)) for c in choices]:
                raise ValueError("Live root actions differ from TAG search actions")
            if not choices:
                raise ValueError("No legal root setup actions")
            tree = _TreeNode(root)
            retained = 1
            # Rank each TAG-legal settlement-and-road pair by public current-board
            # production. Keep EVERY action eligible; the prior only steers finite
            # search effort and is never counted as a terminal reward.
            root_pips = {c["index"]: extract_candidate_features(root, c)["totalPips"]
                         for c in choices}
            ranked_root = sorted(choices, key=lambda c: (
                -root_pips[c["index"]], -self._rank(root, c), c["index"]))
            # A complete rollout can require up to eight transitions. Do not
            # quietly drop legal root actions to fit a smaller resource budget.
            remaining = 8 - sum(v["owner"] >= 0 for v in root["board"]["vertices"])
            if (self.simulations < len(choices) or self.transitions < len(choices) * remaining
                    or self.retained_limit <= len(choices)):
                reason = "insufficient-budget-for-all-root-actions"
            else:
                try:
                    for _ in range(self.simulations):
                        path = [tree]
                        node = tree
                        while not node.observation["terminalSetup"]:
                            local = node.observation
                            unexpanded = [c["index"] for c in local["choices"]
                                          if c["index"] not in node.children]
                            if unexpanded:
                                # At the root cover all actions first; elsewhere favour
                                # acting-seat provisional quality, preserving road alternatives.
                                index = (next(c["index"] for c in ranked_root if c["index"] in unexpanded)
                                         if node is tree else
                                         min((c for c in local["choices"] if c["index"] in unexpanded),
                                             key=lambda c: (-self._rank(local, c), c["index"]))["index"])
                                if used >= self.transitions or retained >= self.retained_limit:
                                    reason = "transition-or-retained-node-limit"
                                    break
                                child = sim.branch(local, index)
                                used += 1
                                node = _TreeNode(child)
                                path[-1].children[index] = node
                                path.append(node)
                                retained += 1
                                break
                            index = self._select(node, root_pips if node is tree else None)
                            node = node.children[index]
                            path.append(node)
                        if reason:
                            break
                        temporary = []
                        leaf = node.observation
                        try:
                            while not leaf["terminalSetup"]:
                                if used >= self.transitions:
                                    reason = "transition-limit-during-rollout"
                                    break
                                leaf = sim.branch(leaf, self._rollout_choice(leaf))
                                temporary.append(leaf)
                                used += 1
                            if reason:
                                break
                            values = self.evaluator.evaluate_setup(extract_setup_features(leaf))
                            if set(values) != set(range(4)):
                                raise ValueError("Evaluator must return four seat utilities")
                            for ancestor in path:
                                ancestor.visits += 1
                                for p in range(4):
                                    ancestor.totals[p] += values[p]
                            completed += 1
                        finally:
                            for temp in reversed(temporary):
                                sim.release(temp)
                except (RuntimeError, MemoryError) as exc:
                    # TAG handle exhaustion and JVM errors are not evidence of a
                    # successful search; preserve only a fully covered root.
                    reason = "search-resource-error: " + str(exc)
            covered = all(c["index"] in tree.children and tree.children[c["index"]].visits
                          for c in choices)
            if not covered:
                reason = reason or "root-coverage-incomplete"
                index = ranked_root[0]["index"]  # deterministic best public-pip legal fallback
            else:
                # With ~100 root actions, a small budget often gives many actions
                # identical visit counts. Breaking that tie by list index alone
                # disregards the terminal scores (including production pips).
                index = max((c["index"] for c in choices),
                            key=lambda i: (tree.children[i].visits,
                                           tree.children[i].totals[self.seat] / tree.children[i].visits,
                                           root_pips[i], -i))
            self.diagnostics = {"version": self.VERSION, "seat": self.seat, "seed": self.seed,
                                "simulationsRequested": self.simulations, "simulationsCompleted": completed,
                                "transitionBudget": self.transitions, "transitionsUsed": used,
                                "retainedNodeLimit": self.retained_limit, "retainedNodes": retained,
                                "exploration": self.exploration, "rolloutModel": self.rollout_model,
                                "opponentModel": "self-interested-greedy-public-setup",
                                "rootActionCount": len(choices),
                                "rootActionPips": {str(i): pips for i, pips in root_pips.items()},
                                "rootPipPriorWeight": ROOT_PIP_PRIOR_WEIGHT,
                                "bestLegalRootPips": max(root_pips.values()),
                                "chosenRootPips": root_pips[index], "rootVisits": {
                                    str(c["index"]): tree.children[c["index"]].visits if c["index"] in tree.children else 0
                                    for c in choices}, "rootMeanUtilities": {
                                    str(i): tree.children[i].totals[self.seat] / tree.children[i].visits
                                    for i in tree.children if tree.children[i].visits},
                                "fallbackReason": reason,
                                "fallbackPolicy": "highest-legal-pips-then-public-fit" if not covered else None,
                                "chosenIndex": index,
                                "elapsedSeconds": time.monotonic() - started}
            return index


# Keep existing imports working for first-placement-only experiments.
MCTSFirstPlacementPolicy = MCTSSetupPlacementPolicy


def diagnostic_features(java_env) -> list[dict]:
    """Return unscored first-action features; never changes the live game."""
    with SetupSimulator(java_env) as simulator:
        return [{"index": c["index"], **extract_candidate_features(simulator.root, c)}
                for c in simulator.root["choices"]]
