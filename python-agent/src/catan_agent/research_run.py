"""Four-seat Catan: independent setup and playing policies, with a pre-roll TAG board checkpoint.

Example (with PyTAG and PYTAG_JAR_PATH installed):
python -m catan_agent.research_run --output metrics/out/mixed-42.json --seed 42 \
  --seat-setup research research random tag-mcts \
  --seat-play tag-mcts tag-mcts random tag-mcts --stop-after-setup
"""
import argparse
import hashlib
import json
import random
import sys
import webbrowser
from pathlib import Path

from catan_agent.setup_preview import write_preview

from catan_agent.algorithms.setup import MCTSSetupPlacementPolicy, SetupSimulator
from catan_agent.controller import BestProduction, Control, SeededRandom, validate_index

SETUP_POLICIES = ("research", "random", "tag-mcts", "production")
PLAY_POLICIES = ("tag-mcts", "random", "baseline")
DEFAULT_PROFILE = "json/players/gameSpecific/Catan/Catan_HiBudget.json"


def route_action(seat, state, choices, action_names, setup_policies, play_policies,
                 setup_agents, play_agents, java_env):
    """TAG chooses legal actions; Python chooses one live index from the configured role."""
    if state["phase"] == "Setup":
        name = setup_policies[seat]
        if name == "tag-mcts":
            return java_env.chooseCatanMCTSAction(seat, "setup")
        return setup_agents[seat].choose(state, choices)
    name = play_policies[seat]
    if name == "tag-mcts":
        return java_env.chooseCatanMCTSAction(seat, "play")
    if name == "random":
        return play_agents[seat].randrange(len(action_names))
    return play_agents[seat].choose(state, choices, action_names)


def run(output: Path, seed: int, setup: list[str], play: list[str], profile: Path = Path(DEFAULT_PROFILE),
        simulations: int = 256, transitions: int = 12000, exploration: float = 0.25,
        rollout: str = "greedy", checkpoint_json: Path | None = None,
        checkpoint_png: Path | None = None, pause: bool = False, stop_after_setup: bool = False,
        max_decisions: int = 10000, preview_setup: bool = False,
        preview_delay_ms: int = 1500, open_preview: bool = False):
    from pytag.pyTAG import MultiAgentPyTAG
    if len(setup) != 4 or any(p not in SETUP_POLICIES for p in setup):
        raise ValueError("Specify exactly four setup policies: " + ", ".join(SETUP_POLICIES))
    if len(play) != 4 or any(p not in PLAY_POLICIES for p in play):
        raise ValueError("Specify exactly four playing policies: " + ", ".join(PLAY_POLICIES))
    if max_decisions < 8:
        raise ValueError("At least eight decisions are needed to complete setup")
    checkpoint_json = checkpoint_json or output.with_name(output.stem + "-setup.json")
    checkpoint_png = checkpoint_png or output.with_name(output.stem + "-setup.png")
    if len({output.absolute(), checkpoint_json.absolute(), checkpoint_png.absolute()}) != 3:
        raise ValueError("Result, checkpoint and image paths must differ")
    preview_path = output.with_name(output.stem + "-setup-preview.html")
    frame_dir = output.with_name(output.stem + "-setup-frames")
    if (preview_setup or open_preview) and preview_delay_ms < 100:
        raise ValueError("Preview delay must be at least 100 ms")
    if open_preview and not preview_setup:
        raise ValueError("--open-preview requires --preview-setup")
    for path in (output, checkpoint_json, checkpoint_png, *((preview_path, frame_dir) if preview_setup else ())):
        if path.exists():
            raise FileExistsError(path)
    needs_mcts = "tag-mcts" in setup + play
    if needs_mcts and not profile.is_file():
        raise FileNotFoundError(profile)
    profile_digest = hashlib.sha256(profile.read_bytes()).hexdigest() if needs_mcts else None
    metadata = {"inputSeed": seed, "seatPolicies": {str(p): {
        "setup": setup[p], "play": play[p], "setupSeed": seed + 100 + p,
        "playSeed": seed + 200 + p} for p in range(4)},
        "tagMCTSProfile": str(profile) if needs_mcts else None,
        "tagMCTSProfileSha256": profile_digest,
        "researchSetup": {"version": MCTSSetupPlacementPolicy.VERSION, "simulations": simulations,
                          "transitions": transitions, "exploration": exploration, "rolloutModel": rollout},
        "searchOpponentModel": "self-interested-greedy-public-setup",
        "checkpoint": "after-eight-placements-before-first-roll",
        "checkpointImage": str(checkpoint_png)}
    env = MultiAgentPyTAG(["python"] * 4, game_id="Catan", seed=seed, obs_type="json")
    try:
        java = env._java_env
        java.configureCatanExperiment(str(output), json.dumps(metadata))
        java.configureCatanPreRollCheckpoint()
        for seat in range(4):
            if setup[seat] == "tag-mcts":
                java.configureCatanMCTS(seat, "setup", str(profile), seed + 100 + seat)
            if play[seat] == "tag-mcts":
                java.configureCatanMCTS(seat, "play", str(profile), seed + 200 + seat)
        setup_agents = [MCTSSetupPlacementPolicy(lambda: SetupSimulator(java), p, seed + 100 + p,
                        simulations, transitions, exploration, rollout) if setup[p] == "research" else
                        SeededRandom(seed + 100 + p) if setup[p] == "random" else
                        BestProduction() if setup[p] == "production" else None for p in range(4)]
        play_agents = [random.Random(seed + 200 + p) if play[p] == "random" else
                       Control(seed + 200 + p) if play[p] == "baseline" else None for p in range(4)]
        obs, _ = env.reset()
        placements = [0] * 4
        frames = []
        for _ in range(max_decisions):
            seat = env.getPlayerID()
            state = json.loads(str(obs[seat]))
            mask = env.get_action_mask()
            actions = list(java.getActions())
            if not actions or len(mask) != len(actions):
                raise RuntimeError("Missing or mismatched live actions")
            choices = json.loads(str(java.getCatanSetupActionsJson()))
            names = [str(a.getClass().getSimpleName()) for a in actions]
            is_setup = state["phase"] == "Setup"
            if is_setup and len(choices) != len(actions):
                raise RuntimeError("Incomplete TAG setup choices")
            index = route_action(seat, state, choices, names, setup, play, setup_agents, play_agents, java)
            validate_index(index, mask)
            if is_setup and setup[seat] == "research":
                live = json.loads(str(java.getCatanSetupActionsJson()))
                def identity(c):
                    return c["settlementVertexId"], c["roadEdgeId"]
                if [(c["index"], identity(c)) for c in choices] != [
                        (c["index"], identity(c)) for c in live]:
                    raise RuntimeError("Research setup root no longer matches the live actions")
                diagnostics = dict(setup_agents[seat].diagnostics)
                diagnostics["placementNumber"] = placements[seat] + 1
                java.recordCatanSetupSearchDiagnostics(json.dumps(diagnostics))
            if is_setup:
                placements[seat] += 1
            obs, _, done, _ = env.step(index)
            if preview_setup and is_setup:
                frame_dir.mkdir(parents=True, exist_ok=True)
                frame_file = frame_dir / f"{sum(placements):02d}-seat-{seat}.png"
                java.saveCatanBoardPng(str(frame_file))
                frames.append({"image": str(frame_file), "seat": seat, "method": setup[seat],
                               "settlementVertexId": choices[index]["settlementVertexId"],
                               "roadEdgeId": choices[index]["roadEdgeId"]})
            if java.isCatanBeforeFirstRoll():
                if placements != [2] * 4:
                    raise RuntimeError("Checkpoint reached before eight placements")
                checkpoint = json.loads(str(java.getCatanSetupCheckpointJson()))
                checkpoint["image"] = str(checkpoint_png)
                # Render the *live* TAG board before any main-game roll.
                java.saveCatanBoardPng(str(checkpoint_png))
                if preview_setup:
                    write_preview(preview_path, frames, preview_delay_ms)
                    checkpoint["preview"] = str(preview_path)
                    if open_preview:
                        webbrowser.open(preview_path.resolve().as_uri())
                checkpoint_json.parent.mkdir(parents=True, exist_ok=True)
                checkpoint_json.write_text(json.dumps(checkpoint, indent=2) + "\n")
                if stop_after_setup:
                    return checkpoint
                if pause:
                    if not sys.stdin.isatty():
                        raise RuntimeError("Interactive pause requires a terminal; checkpoint was saved")
                    view = preview_path if preview_setup else checkpoint_png
                    input(f"Pre-roll setup view: {view}. Press Enter to roll and continue...")
                java.resumeCatanFirstRoll()
                env._update_data()  # Refresh the PyTAG client's mask/observation after resume.
                obs = {env.getPlayerID(): env._last_obs_vector}
            if done:
                if placements != [2] * 4 or not output.exists():
                    raise RuntimeError("Game ended without a complete outcome record")
                return json.loads(output.read_text())
        raise RuntimeError(f"Game exceeded {max_decisions} decisions; checkpoint remains available")
    finally:
        env.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--seed", type=int, default=42)
    parser.add_argument("--seat-setup", nargs=4, choices=SETUP_POLICIES, required=True)
    parser.add_argument("--seat-play", nargs=4, choices=PLAY_POLICIES, required=True)
    parser.add_argument("--tag-mcts-profile", type=Path, default=Path(DEFAULT_PROFILE))
    parser.add_argument("--research-simulations", type=int, default=256)
    parser.add_argument("--research-transitions", type=int, default=12000)
    parser.add_argument("--research-exploration", type=float, default=0.25)
    parser.add_argument("--research-rollout", choices=("greedy", "epsilon-greedy"), default="greedy")
    parser.add_argument("--checkpoint-json", type=Path)
    parser.add_argument("--checkpoint-png", type=Path)
    parser.add_argument("--pause-before-roll", action="store_true")
    parser.add_argument("--stop-after-setup", action="store_true")
    parser.add_argument("--preview-setup", action="store_true", help="Save eight TAG-rendered move frames and an HTML slideshow")
    parser.add_argument("--preview-delay-ms", type=int, default=1500)
    parser.add_argument("--open-preview", action="store_true", help="Open the slideshow in a browser at the pre-roll checkpoint")
    parser.add_argument("--max-decisions", type=int, default=10000)
    args = parser.parse_args()
    result = run(args.output, args.seed, args.seat_setup, args.seat_play, args.tag_mcts_profile,
                 args.research_simulations, args.research_transitions, args.research_exploration,
                 args.research_rollout, args.checkpoint_json, args.checkpoint_png,
                 args.pause_before_roll, args.stop_after_setup, args.max_decisions,
                 args.preview_setup, args.preview_delay_ms, args.open_preview)
    print(json.dumps(result.get("outcome", {"checkpoint": result.get("image")}), indent=2))


if __name__ == "__main__":
    main()
