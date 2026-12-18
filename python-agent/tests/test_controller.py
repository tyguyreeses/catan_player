import unittest
from catan_agent.controller import validate_index, BestProduction, choose_action


class ControllerTest(unittest.TestCase):
    def test_only_first_placement_uses_seat_policy(self):
        class Policy:
            def __init__(self, index): self.index = index
            def choose(self, *_): return self.index
        class Baseline:
            def choose(self, *_): return 99
        policies = [Policy(i) for i in range(4)]
        for player in range(4):
            counts = [0] * 4
            self.assertEqual(choose_action(player, {"phase": "Setup"}, [], [], counts, policies, Baseline()), player)
            counts[player] += 1
            self.assertEqual(choose_action(player, {"phase": "Setup"}, [], [], counts, policies, Baseline()), 99)
            self.assertEqual(choose_action(player, {"phase": "Main"}, [], [], counts, policies, Baseline()), 99)

    def test_rejects_invalid_indices(self):
        for value in (-1, 2, True, 1.0, 1):
            with self.assertRaises(ValueError):
                validate_index(value, [True, False])
        self.assertEqual(validate_index(0, [True]), 0)

    def test_production_prefers_better_vertex(self):
        observation = {"board": {"tiles": [
            {"number": 6, "vertexIds": [12]}, {"number": 3, "vertexIds": [9]}]}}
        self.assertEqual(BestProduction().choose(observation, [
            {"index": 0, "settlementVertexId": 9},
            {"index": 1, "settlementVertexId": 12}]), 1)


if __name__ == "__main__":
    unittest.main()
