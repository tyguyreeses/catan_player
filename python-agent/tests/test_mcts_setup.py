"""Scripted TAG-shaped tree: selection is owned by the acting seat, not seat zero."""
import copy
import unittest
from unittest.mock import patch

from catan_agent.algorithms.setup import MCTSFirstPlacementPolicy


def choice(index, score=0):
    return {"index": index, "settlementVertexId": index + 1,
            "roadEdgeId": index + 10, "score": score}


class ScriptedSimulator:
    def __init__(self):
        self.root = self.node((), 0)
        self.next_handle = 1
        self.released = []
        self.closed = False
        self.branches = 0

    def node(self, path, handle):
        terminal = len(path) == 3
        # Root is seat 1 after seat 0's real placement; seat 3 acts twice.
        actor = (1, 3, 3)[len(path)] if not terminal else None
        rewards = {(0, 0, 0): {0: 0, 1: -50, 2: 0, 3: 8},
                   (0, 0, 1): {0: 0, 1: -50, 2: 0, 3: 10},
                   (0, 1, 0): {0: 0, 1: 20, 2: 0, 3: 0},
                   (0, 1, 1): {0: 0, 1: 20, 2: 0, 3: 1},
                   (1, 0, 0): {0: 0, 1: 8, 2: 0, 3: 7},
                   (1, 0, 1): {0: 0, 1: 8, 2: 0, 3: 9},
                   (1, 1, 0): {0: 0, 1: 10, 2: 0, 3: 0},
                   (1, 1, 1): {0: 0, 1: 10, 2: 0, 3: 1}}
        return {"handle": handle, "playerId": actor, "terminalSetup": terminal,
                "firstSettlementVertexIds": {"0": 99}, "board": {
                    "vertices": [{"id": 99, "owner": 0, "port": None},
                                 {"id": 1, "owner": -1, "port": None},
                                 {"id": 2, "owner": -1, "port": None}],
                    "tiles": [], "roads": [{"id": 10, "owner": -1, "endpointVertexIds": [1, 99]},
                                          {"id": 11, "owner": -1, "endpointVertexIds": [2, 99]}]}, "path": path,
                "leaf": rewards.get(path), "choices": [] if terminal else [choice(0), choice(1)]}

    def __enter__(self):
        return self

    def __exit__(self, *_):
        self.closed = True

    def branch(self, parent, index):
        self.branches += 1
        node = self.node(parent["path"] + (index,), self.next_handle)
        self.next_handle += 1
        return node

    def release(self, node):
        self.released.append(node["handle"])


class LeafEvaluator:
    def evaluate_setup(self, features):
        return features["leaf"]


class MCTSTest(unittest.TestCase):
    def policy(self, simulator, **kwargs):
        policy = MCTSFirstPlacementPolicy(lambda: simulator, 1, 123, evaluator=LeafEvaluator(),
                                          **kwargs)
        policy._rank = lambda node, c: (10 if node["path"] == (0,) and c["index"] == 0 else
                                        9 if node["path"] == (1,) and c["index"] == 0 else
                                        1 if node["path"] in ((0, 0), (1, 0)) and c["index"] == 1 else 0)
        return policy

    def test_actor_utility_and_consecutive_moves_with_vector_backup(self):
        sim = ScriptedSimulator()
        sim.root["choices"][0]["score"] = 20  # provisional pips favour the losing action
        with patch("catan_agent.algorithms.setup.extract_setup_features", side_effect=lambda n: (
                {"leaf": n["leaf"]} if n["terminalSetup"] else self.fail("Scored incomplete node"))):
            policy = self.policy(sim, simulations=160, transitions=600)
            selected = policy.choose({}, sim.root["choices"])
        self.assertEqual(selected, 1)  # seat 3 takes the damaging reply under root action 0
        self.assertEqual(policy.diagnostics["rootActionCount"], 2)
        self.assertGreater(policy.diagnostics["rootVisits"]["1"], policy.diagnostics["rootVisits"]["0"])
        self.assertEqual(policy.diagnostics["simulationsCompleted"], 160)
        self.assertIsNone(policy.diagnostics["fallbackReason"])
        self.assertEqual(sim.branches, policy.diagnostics["transitionsUsed"])
        self.assertTrue(sim.closed)
        self.assertTrue(sim.released)  # rollout handles were freed, retained tree handles were not

    def test_equal_root_visits_use_completed_utility_not_action_list_order(self):
        sim = ScriptedSimulator()
        policy = self.policy(sim, simulations=2, transitions=14)
        with patch("catan_agent.algorithms.setup.extract_setup_features",
                   side_effect=lambda n: {"leaf": n["leaf"]}):
            self.assertEqual(policy.choose({}, sim.root["choices"]), 1)
        self.assertEqual(policy.diagnostics["rootVisits"], {"0": 1, "1": 1})
        self.assertGreater(policy.diagnostics["rootMeanUtilities"]["1"],
                           policy.diagnostics["rootMeanUtilities"]["0"])

    def test_insufficient_budget_falls_back_legally_without_search(self):
        sim = ScriptedSimulator()
        policy = self.policy(sim, simulations=1, transitions=1)
        with patch.object(policy, "_rank", side_effect=lambda _, c: c["score"]):
            actions = [choice(0, 1), choice(1, 5)]
            sim.root["choices"] = copy.deepcopy(actions)
            self.assertEqual(policy.choose({}, actions), 1)
        self.assertEqual(sim.branches, 0)
        self.assertEqual(policy.diagnostics["fallbackReason"], "insufficient-budget-for-all-root-actions")
        self.assertTrue(sim.closed)

    def test_epsilon_rollouts_do_not_randomize_budget_fallback(self):
        sim = ScriptedSimulator()
        actions = [choice(0, 1), choice(1, 5)]
        sim.root["choices"] = actions
        policy = self.policy(sim, simulations=1, transitions=1, rollout_model="epsilon-greedy")
        with patch.object(policy, "_rank", side_effect=lambda _, c: c["score"]):
            for _ in range(10):
                self.assertEqual(policy.choose({}, actions), 1)
        self.assertEqual(policy.diagnostics["fallbackPolicy"], "highest-legal-pips-then-public-fit")

    def test_temporary_rollout_handles_release_on_scoring_error(self):
        sim = ScriptedSimulator()
        policy = self.policy(sim, simulations=2, transitions=20)
        with patch("catan_agent.algorithms.setup.extract_setup_features",
                   side_effect=ValueError("incomplete or corrupt leaf")):
            with self.assertRaisesRegex(ValueError, "corrupt leaf"):
                policy.choose({}, sim.root["choices"])
        self.assertTrue(sim.closed)
        self.assertTrue(sim.released)

    def test_root_checks_road_alternatives_and_seat(self):
        sim = ScriptedSimulator()
        sim.root["choices"][1]["settlementVertexId"] = sim.root["choices"][0]["settlementVertexId"]
        policy = self.policy(sim, simulations=2, transitions=20)
        with self.assertRaises(ValueError):
            policy.choose({}, [sim.root["choices"][0], {**sim.root["choices"][1], "roadEdgeId": 99}])
        self.assertTrue(sim.closed)
        sim = ScriptedSimulator()
        sim.root["playerId"] = 0
        policy = self.policy(sim, simulations=2, transitions=20)
        with self.assertRaises(ValueError):
            policy.choose({}, sim.root["choices"])
        sim = ScriptedSimulator()
        sim.root["firstSettlementVertexIds"]["1"] = 42
        policy = self.policy(sim, simulations=2, transitions=20)
        with self.assertRaises(ValueError):
            policy.choose({}, sim.root["choices"])

    def test_second_placement_root_uses_remaining_placements_not_first_seat_count(self):
        sim = ScriptedSimulator()
        sim.root["board"]["vertices"].extend({"id": 100 + p, "owner": p} for p in range(1, 4))
        sim.root["firstSettlementVertexIds"].update({"1": 101, "2": 102, "3": 103})
        policy = self.policy(sim, simulations=2, transitions=9)
        with patch("catan_agent.algorithms.setup.extract_setup_features",
                   side_effect=lambda n: {"leaf": n["leaf"]}):
            policy.choose({}, sim.root["choices"])
        self.assertEqual(policy.diagnostics["simulationsCompleted"], 2)
        self.assertIsNone(policy.diagnostics["fallbackReason"])

    def test_fixed_seed_repeats_search(self):
        results = []
        for _ in range(2):
            sim = ScriptedSimulator()
            with patch("catan_agent.algorithms.setup.extract_setup_features",
                       side_effect=lambda n: {"leaf": n["leaf"]}):
                policy = self.policy(sim, simulations=30, transitions=120)
                results.append((policy.choose({}, sim.root["choices"]), policy.diagnostics["rootVisits"]))
        self.assertEqual(results[0], results[1])


if __name__ == "__main__":
    unittest.main()
