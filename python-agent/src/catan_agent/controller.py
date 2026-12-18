"""Four-seat Catan experiment. Run with PYTAG_JAR_PATH=target/TAG-pytag.jar.

Example: python -m catan_agent.controller --output metrics/out/catan-42.json
"""
import argparse
import json
import random
import sys
from pathlib import Path


def validate_index(index, mask):
    if isinstance(index, bool) or not isinstance(index, int) or index < 0 or index >= len(mask) or not mask[index]:
        raise ValueError(f"Invalid or stale legal action index: {index}")
    return index


class SeededRandom:
    def __init__(self, seed):
        self.rng = random.Random(seed)

    def choose(self, observation, choices):
        return self.rng.choice(choices)["index"]


class BestProduction:
    """Prefer high-pip settlement vertices; break ties by original legal index."""
    pips = {2: 1, 3: 2, 4: 3, 5: 4, 6: 5, 8: 5, 9: 4, 10: 3, 11: 2, 12: 1}

    def choose(self, observation, choices):
        tiles = observation["board"]["tiles"]
        return max(choices, key=lambda c: (
            sum(self.pips.get(t["number"], 0) for t in tiles
                if c["settlementVertexId"] in t["vertexIds"]), -c["index"]))["index"]


class Control:
    def __init__(self, seed):
        self.rng = random.Random(seed)

    def choose(self, observation, choices, action_names):
        # Shared continuation, including all second placements; bounded by TAG's legal list.
        if observation["phase"] == "Setup":
            return self.rng.choice(choices)["index"]
        builds = [i for i, name in enumerate(action_names) if name.startswith(("Build", "Buy", "Place", "Play"))]
        if builds and self.rng.random() < .65:
            return self.rng.choice(builds)
        if "DoNothing" in action_names:
            return action_names.index("DoNothing")
        return self.rng.randrange(len(action_names))


def choose_action(pid, state, choices, action_names, placements, policies, control):
    if state["phase"] == "Setup" and placements[pid] == 0:
        return policies[pid].choose(state, choices)
    return control.choose(state, choices, action_names)


def run(output: Path, seed: int, policy_names: list[str], control_seed: int, max_decisions: int = 10000,
        diagnose_setup: bool = False, mcts_simulations: int = 256, mcts_transitions: int = 12000,
        mcts_exploration: float = 0.25, mcts_rollout: str = "greedy"):
    from pytag.pyTAG import MultiAgentPyTAG
    if len(policy_names) != 4 or any(name not in ("random", "production", "mcts") for name in policy_names):
        raise ValueError("Supply exactly four policies: random, production or mcts")
    if output.exists():
        raise FileExistsError(output)
    env = MultiAgentPyTAG(["python"] * 4, game_id="Catan", seed=seed, obs_type="json")
    try:
        metadata = {"inputSeed": seed,
                    "seatPolicies": {str(i): {"name": name, "seed": seed + 100 + i if name in ("random", "mcts") else None}
                                     for i, name in enumerate(policy_names)},
                    "controlPolicy": "seeded-build-biased-v1", "controlSeed": control_seed}
        if "mcts" in policy_names:
            metadata["searchOpponentModel"] = "self-interested-greedy-public-setup"
            metadata["realControlPolicy"] = "seeded-build-biased-v1"
            metadata["setupSearchConfig"] = {"version": "setup-multiplayer-uct-v4",
                "simulations": mcts_simulations, "transitions": mcts_transitions,
                "exploration": mcts_exploration, "rolloutModel": mcts_rollout}
        env._java_env.configureCatanExperiment(str(output), json.dumps(metadata))
        from catan_agent.algorithms.setup import MCTSFirstPlacementPolicy, SetupSimulator
        policies = [SeededRandom(seed + 100 + i) if name == "random" else
                    MCTSFirstPlacementPolicy(lambda: SetupSimulator(env._java_env), i, seed + 100 + i,
                        mcts_simulations, mcts_transitions, mcts_exploration, mcts_rollout)
                    if name == "mcts" else BestProduction()
                    for i, name in enumerate(policy_names)]
        control = Control(control_seed)
        placements = [0] * 4
        obs, _ = env.reset()
        for _ in range(max_decisions):
            pid = env.getPlayerID()
            state = json.loads(str(obs[pid]))
            mask = env.get_action_mask()
            actions = list(env._java_env.getActions())
            if not actions or len(mask) != len(actions):
                raise RuntimeError("Legal action list/mask mismatch")
            choices = json.loads(str(env._java_env.getCatanSetupActionsJson()))
            if state["phase"] == "Setup" and len(choices) != len(actions):
                raise RuntimeError("Missing setup descriptors")
            names = [str(a.getClass().getSimpleName()) for a in actions]
            if diagnose_setup and state["phase"] == "Setup" and placements[pid] == 0:
                from catan_agent.algorithms.setup import diagnostic_features
                print(json.dumps({"seat": pid, "setupFeatures": diagnostic_features(env._java_env)}), file=sys.stderr)
            index = choose_action(pid, state, choices, names, placements, policies, control)
            validate_index(index, mask)
            if state["phase"] == "Setup" and placements[pid] == 0 and policy_names[pid] == "mcts":
                # Search indices belong to the root, never to hypothetical children.
                live = json.loads(str(env._java_env.getCatanSetupActionsJson()))
                def identity(c):
                    return c["settlementVertexId"], c["roadEdgeId"]
                if [identity(c) for c in choices] != [identity(c) for c in live] or identity(choices[index]) != identity(live[index]):
                    raise RuntimeError("Stale MCTS root action")
                env._java_env.recordCatanSetupSearchDiagnostics(json.dumps(policies[pid].diagnostics))
            if state["phase"] == "Setup":
                placements[pid] += 1
            obs, _, done, _ = env.step(index)
            if done:
                if placements != [2] * 4 or not output.exists():
                    raise RuntimeError("Game finished without completed research record")
                return json.loads(output.read_text())
        raise RuntimeError(f"Game exceeded {max_decisions} decisions; no completed record")
    finally:
        env.close()


def list_setup_features(seed: int) -> list[dict]:
    """Inspect root legal placements without stepping or recording a game."""
    from pytag.pyTAG import MultiAgentPyTAG
    from catan_agent.algorithms.setup import diagnostic_features
    env = MultiAgentPyTAG(["python"] * 4, game_id="Catan", seed=seed, obs_type="json")
    try:
        env.reset()
        return diagnostic_features(env._java_env)
    finally:
        env.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path)
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--control-seed", type=int, default=1234)
    parser.add_argument("--policies", nargs=4, default=["production", "random", "random", "random"])
    parser.add_argument("--diagnose-setup", action="store_true", help="Print unscored features at each first decision during a game")
    parser.add_argument("--features-only", action="store_true", help="Print unscored root choices without playing a game")
    parser.add_argument("--mcts-simulations", type=int, default=256)
    parser.add_argument("--mcts-transitions", type=int, default=12000)
    parser.add_argument("--mcts-exploration", type=float, default=0.25)
    parser.add_argument("--mcts-rollout", choices=("greedy", "epsilon-greedy"), default="greedy")
    args = parser.parse_args()
    if args.features_only:
        print(json.dumps(list_setup_features(args.seed), indent=2))
        return
    if args.output is None:
        parser.error("--output is required unless --features-only is set")
    record = run(args.output, args.seed, args.policies, args.control_seed, diagnose_setup=args.diagnose_setup,
                 mcts_simulations=args.mcts_simulations, mcts_transitions=args.mcts_transitions,
                 mcts_exploration=args.mcts_exploration, mcts_rollout=args.mcts_rollout)
    print(json.dumps(record["outcome"], indent=2))


if __name__ == "__main__":
    main()
