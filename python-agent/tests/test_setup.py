import unittest
from catan_agent.algorithms import setup

from catan_agent.algorithms.setup import (
    extract_candidate_features, extract_setup_features, UnconfiguredEvaluator,
    SetupSimulator, diagnostic_features, WeightedSetupEvaluator, MCTSFirstPlacementPolicy,
)


def completed_board():
    data = board()
    data["vertices"][2]["owner"] = 0
    data["roads"][1]["owner"] = 0
    for p in range(1, 4):
        for j in range(2):
            v = 10 + (p - 1) * 2 + j
            data["vertices"].extend([{"id": v, "owner": p, "port": None},
                                     {"id": v + 10, "owner": -1, "port": None}])
            data["roads"].append({"id": v + 20, "owner": p, "endpointVertexIds": [v, v + 10]})
    return {"board": data, "terminalSetup": True,
            "firstSettlementVertexIds": {"0": 1, "1": 10, "2": 12, "3": 14}}


def board():
    return {"tiles": [
        {"q": 0, "r": 0, "type": "FIELDS", "number": 6, "vertexIds": [1, 2, 3]},
        {"q": 1, "r": 0, "type": "FOREST", "number": 3, "vertexIds": [1, 4]},
        {"q": 2, "r": 0, "type": "DESERT", "number": 0, "vertexIds": [1]},
    ], "vertices": [
        {"id": 1, "owner": 0, "port": "GENERIC"},
        {"id": 2, "owner": -1, "port": None},
        {"id": 4, "owner": -1, "port": None},
    ], "roads": [
        {"id": 7, "owner": 0, "endpointVertexIds": [1, 2]},
        {"id": 8, "owner": -1, "endpointVertexIds": [1, 4]},
    ]}


class SetupFeaturesTest(unittest.TestCase):
    def test_production_and_distinct_road_choices(self):
        data = {"board": board()}
        first = extract_candidate_features(data, {"settlementVertexId": 1, "roadEdgeId": 7})
        second = extract_candidate_features(data, {"settlementVertexId": 1, "roadEdgeId": 8})
        self.assertEqual(first["resourceCounts"], {"GRAIN": 1, "LUMBER": 1})
        self.assertEqual(first["resourcePips"], {"GRAIN": 5, "LUMBER": 2})
        self.assertEqual(first["totalPips"], 7)
        self.assertEqual(first["distinctResources"], 2)
        self.assertEqual(first["adjacentTileCount"], 3)
        self.assertEqual(first["port"], "GENERIC")
        self.assertNotEqual(first["roadEndpointVertexIds"], second["roadEndpointVertexIds"])
        with self.assertRaises(ValueError):
            extract_candidate_features(data, {"settlementVertexId": 1, "roadEdgeId": 99})

    def test_setup_aggregates_per_settlement_and_keeps_owned_roads(self):
        result = extract_setup_features(completed_board())[0]
        self.assertEqual(result["resourceCounts"], {"GRAIN": 1, "LUMBER": 2})
        self.assertEqual(result["totalPips"], 9)
        self.assertEqual(result["roadEdgeIds"], [7, 8])

    def test_combination_expansion_and_opponent_discount(self):
        def player(resources, expansion=()):
            return {"resourcePips": {r: 2 for r in resources},
                    "totalPips": 20, "firstSettlementPips": 10,
                    "expansionSpotPips": list(expansion), "openRoads": 0, "blockedRoads": 0}
        scorer = WeightedSetupEvaluator()
        base = {0: player(["BRICK", "LUMBER"], [6]),
                1: player(["LUMBER", "GRAIN", "WOOL"], [6]),
                2: player(["ORE", "GRAIN", "WOOL"], [6]),
                3: player(["BRICK", "LUMBER", "ORE", "GRAIN", "WOOL"], [6])}
        scores = scorer.position_scores(base)
        self.assertEqual(scores[0], 100 + 20 + 7 + 6 * (0.25 + 0.25))
        self.assertEqual(scores[1], 100 + 20 - 6 + 6 * 0.25)
        self.assertEqual(scores[2], 100 + 20 + 8 + 6 * 0.25)
        self.assertEqual(scores[3], 100 + 20 + 10 + 6 * (0.25 + 0.15 + 0.25))
        utilities = scorer.evaluate_setup(base)
        self.assertAlmostEqual(utilities[0], scores[0] - 0.35 * scores[3])
        boosted = {**base, 3: {**base[3], "totalPips": 30}}
        self.assertAlmostEqual(scorer.evaluate_setup(boosted)[0] - utilities[0], -0.35 * 50)
        self.assertAlmostEqual(scorer.evaluate_setup(boosted)[3] - utilities[3], 50)
        with self.assertRaises(ValueError):
            scorer.evaluate_setup({0: base[0]})

    def test_road_expansion_obeys_distance_and_counts_best_spot(self):
        data = {"tiles": [{"q": 0, "r": 0, "type": "HILLS", "number": 6,
                            "vertexIds": [1, 2]},
                           {"q": 1, "r": 0, "type": "FIELDS", "number": 8,
                            "vertexIds": [3]}],
                "vertices": [{"id": i, "owner": 0 if i == 1 else -1, "port": None}
                             for i in (1, 2, 3)],
                "roads": [{"id": 7, "owner": 0, "endpointVertexIds": [1, 2]},
                          {"id": 8, "owner": -1, "endpointVertexIds": [2, 3]}]}
        self.assertEqual(setup._road_expansion(data, 0), ([5], 1, 0))
        data["vertices"][2]["owner"] = 1
        self.assertEqual(setup._road_expansion(data, 0), ([], 0, 1))

    def test_first_pip_targets_are_soft_and_second_has_no_threshold(self):
        scorer = WeightedSetupEvaluator()
        def player(first):
            return {"resourcePips": {}, "totalPips": 20, "firstSettlementPips": first,
                    "expansionSpotPips": [], "openRoads": 0, "blockedRoads": 0}
        base = {0: player(10), 1: player(9), 2: player(10), 3: player(10)}
        score = scorer.position_scores(base)
        shortfall = {**base, 0: player(9), 1: player(8)}
        reduced = scorer.position_scores(shortfall)
        self.assertEqual(score[0] - reduced[0], 22)  # two first-pip points and 20-point seat-0 penalty
        self.assertEqual(score[1] - reduced[1], 8)   # two first-pip points and six-point later-seat penalty
        # Total settlement production still contributes regardless of second-settlement pips.
        weaker_second = {**base, 0: {**base[0], "totalPips": 18}}
        self.assertEqual(score[0] - scorer.position_scores(weaker_second)[0], 10)

    def test_road_bonus_and_block_penalty_are_small(self):
        scorer = WeightedSetupEvaluator()
        player = {"resourcePips": {}, "totalPips": 20, "firstSettlementPips": 10,
                  "expansionSpotPips": [], "openRoads": 1, "blockedRoads": 1}
        features = {p: player.copy() for p in range(4)}
        self.assertEqual(scorer.position_scores(features)[0], 100 + 20 + 0.5 - 1)
        features[0] = {**player, "openRoads": 2, "blockedRoads": 0}
        self.assertEqual(scorer.position_scores(features)[0], 100 + 20 + 1)

    def test_first_placement_identity_is_used_at_leaf(self):
        data = completed_board()
        features = extract_setup_features(data)
        self.assertEqual(features[0]["firstSettlementPips"], 7)
        data["terminalSetup"] = False
        with self.assertRaises(ValueError):
            extract_setup_features(data)
        data["terminalSetup"] = True
        data["board"]["vertices"][0]["owner"] = -1
        with self.assertRaises(ValueError):
            extract_setup_features(data)

    def test_unconfigured_evaluator_fails_loudly(self):
        with self.assertRaises(NotImplementedError):
            UnconfiguredEvaluator().evaluate_setup({})

    def test_simulator_closes_and_validates_node_indices(self):
        import json
        class Java:
            def startCatanSetupSearch(self):
                return json.dumps({"handle": 0, "choices": [{"index": 5}]})
            def branchCatanSetupSearch(self, handle, index):
                self.called = (handle, index)
                return 1
            def getCatanSetupSearchNodeJson(self, handle):
                return json.dumps({"handle": handle, "choices": []})
            def closeCatanSetupSearch(self):
                self.closed = True
        java = Java()
        with SetupSimulator(java) as simulator:
            with self.assertRaises(ValueError):
                simulator.branch(simulator.root, 0)
            self.assertEqual(simulator.branch(simulator.root, 5)["handle"], 1)
        self.assertEqual(java.called, (0, 5))
        self.assertTrue(java.closed)


if __name__ == "__main__":
    unittest.main()
