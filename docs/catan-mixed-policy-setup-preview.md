# Preview a mixed-policy Catan setup before a full research run

The new opt-in `python -m catan_agent.research_run` driver uses **independent, per-seat setup and play policies**. Setup means **both** combined settlement-and-road placements in TAG's `0,1,2,3,3,2,1,0` order. `research` uses the Python four-seat setup MCTS, `random` selects a TAG-legal combined action with a seeded RNG, `tag-mcts` delegates to a configured TAG MCTS player, and `production` is the existing pip baseline. During play, choose `tag-mcts`, `random`, or the existing seeded build-biased `baseline` independently for each seat. TAG applies all actions and rolls dice; policies never choose dice outcomes. The research setup search models self-interested hypothetical opponents, not necessarily the real setup assignments.

First build the project, then put **both** the local Python package and the PyTAG client on the same Python interpreter's import path. This checkout's tested PyTAG client is `/tmp/tag-pytag-spike-client`; if you move it, update the second path below (or install that client into your environment). Point `PYTAG_JAR_PATH` to the fresh PyTAG JAR (not `target/TAG.jar`):

```bash
mvn package
export PYTAG_JAR_PATH="$PWD/target/TAG-pytag.jar"
export PYTHONPATH="$PWD/python-agent/src:/tmp/tag-pytag-spike-client"
python -m catan_agent.research_run \
  --output metrics/out/mixed-42.json --seed 42 \
  --seat-setup research random research random \
  --seat-play tag-mcts random tag-mcts random \
  --preview-setup --preview-delay-ms 1500 --stop-after-setup
```

Open `metrics/out/mixed-42-setup-preview.html` in a browser. This local HTML plays **eight actual TAG-rendered board images** in snake order, waits 1.5 seconds between moves, then **holds on the completed pre-roll board**. It has Replay, Previous and Next buttons. `mixed-42-setup-frames/` has the individual PNGs; `mixed-42-setup.png` is the full-size final board, and `mixed-42-setup.json` holds the eight actual placements, experiment metadata, and the board. `--stop-after-setup` stops without rolling; **no `mixed-42.json` full-game result is produced**. The setup snapshot is from the live state before TAG rolls the first dice, not from a re-created board or a post-roll observation.

To **resume the same game** after inspecting the setup instead, replace `--stop-after-setup` with `--pause-before-roll --open-preview`. Run in an interactive terminal; the browser slideshow opens at the checkpoint and the live game waits for Enter. Take time to inspect frame eight, then press Enter to make the pending dice roll and proceed. Without either flag, the game continues automatically after saving the checkpoint. A successful full game writes the `--output` JSON with results; if it reaches `--max-decisions` first, the setup checkpoint remains but no complete outcome record is written. Use unique output names: existing result, checkpoint, image, or frame-directory paths are not overwritten. `--open-preview` only opens a local file in your browser; no web server is needed.

`--tag-mcts-profile` defaults to `json/players/gameSpecific/Catan/Catan_HiBudget.json` (400 ms). TAG agents have independent seeds/state for setup and play. `--research-simulations`, `--research-transitions`, `--research-exploration`, and `--research-rollout` tune the Python setup MCTS; keep them fixed when comparing policies. The full-game high-budget TAG MCTS may take a long time over many decisions. This preview is a sanity check of placements, **not evidence that the heuristic is optimal**. The legacy `catan_agent.controller` and v1 report format remain unchanged.
