I felt like Settlers of Catan is a very luck-based game and that the biggest strategic decision was your initial settlement placement. As long as you didn’t play poorly, a better initial setup had a much larger impact on the final outcome of the game than good strategy.

I wanted to design an algorithm that would place settlements in the most optimal position according to research I did learning from professional Catan players: prioritizing strategies like pip count, resource coverage, combinations like ore wheat sheep, brick/wood, road direction, and trading posts. These features would indicate which next move to explore, and then the final simulated result of all players performing these optimal actions would be scored separately. Then the player would receive additional bonuses for having additional space around them, etc. and penalties for opponents having strong positions or being hemmed into a corner.

I utilized the TAG implementation of settlers of catan and modified it to allow this type of scoring. I compared my settlement placement algorithm with random starting placements, while assigning either random play or TAG's built-in high-budget MCTS for the rest of the game. I wanted to see whether better starting positions improved win rates under those different playing policies. I did not use TAG's built-in MCTS for setup placement or evaluate a weaker MCTS profile.

Below, I’ve outlined my findings:

## Experiment design and preliminary results

I am comparing four-seat games on the same ten input seeds (42–51) under five configurations. The setup policies control both settlement-and-road placements; playing policies control subsequent decisions. Seats are numbered 0–3, in placement order 0, 1, 2, 3, 3, 2, 1, 0. The research setup policy uses public-board TAG-backed multiplayer MCTS (version `setup-multiplayer-uct-v4`, 256 simulations per real placement), scoring completed eight-placement boards using pips, resource coverage, and road expansion prospects. The high-budget playing policy, where used, is TAG MCTS from `json/players/gameSpecific/Catan/Catan_HiBudget.json`. These are separate search agents: the research algorithm does not play the remainder of a game.

## Code I wrote or substantially changed

I built the research-specific components on top of the existing TAG Catan rules and MCTS implementation; the underlying game engine and built-in high-budget MCTS profile are not my original algorithms.

- **Setup search and scoring (new):** [`python-agent/src/catan_agent/algorithms/setup.py`](https://github.com/tyguyreeses/catan_player/blob/master/python-agent/src/catan_agent/algorithms/setup.py) contains my public-board pip/resource/expansion features, weighted evaluator, rollout policy, and four-player setup MCTS. This is the main algorithm being evaluated.
- **Experiment orchestration and visualization (new):** [`python-agent/src/catan_agent/`](https://github.com/tyguyreeses/catan_player/tree/master/python-agent/src/catan_agent) contains the mixed-policy runner (`research_run.py`), baseline policies (`controller.py`), and eight-placement board preview (`setup_preview.py`). These route each seat's setup and later-play decisions independently and record reproducible runs.
- **TAG-backed search and experiment data (new):** [`src/main/java/games/catan/`](https://github.com/tyguyreeses/catan_player/tree/master/src/main/java/games/catan) includes `CatanSetupSearch.java` for disposable legal-action branches, `CatanSetupObservation.java` for public board/action data, and `CatanExperimentRecorder.java` for placements, diagnostics, and outcomes. The search uses TAG's rules rather than reimplementing Catan in Python.
- **Substantial changes to the Python–Java interface:** [`src/main/java/core/PyTAG.java`](https://github.com/tyguyreeses/catan_player/blob/master/src/main/java/core/PyTAG.java) now exposes setup search, board snapshots, experiment recording, and per-seat TAG MCTS action selection. These changes made the research runs possible through PyTAG.
- **Changes to setup-to-play timing:** [`src/main/java/games/catan/CatanForwardModel.java`](https://github.com/tyguyreeses/catan_player/blob/master/src/main/java/games/catan/CatanForwardModel.java) was modified to allow a checkpoint after all eight placements but before the first dice roll, then resume the same game. This lets me inspect the real setup without scoring future dice.
- **Research-specific checks (new):** [`python-agent/tests/`](https://github.com/tyguyreeses/catan_player/tree/master/python-agent/tests), the [Java Catan tests](https://github.com/tyguyreeses/catan_player/tree/master/src/test/java/games/catan), and [`PyTAGCatanSupportTest.java`](https://github.com/tyguyreeses/catan_player/blob/master/src/test/java/core/PyTAGCatanSupportTest.java) cover scoring, policy routing, setup search, and experiment reporting.

Final recorded results (all ten seeds, 42–51, completed for every condition; only full-game outcome files count):

| Setup policy (seats 0 / 1 / 2 / 3) | Playing policy (all seats) | Completed seeds | Wins (seats 0 / 1 / 2 / 3) | Research-setup wins |
| --- | --- | --- | --- | --- |
| random / random / random / random | random | 42–51 (10/10) | 2 / 2 / 2 / 4 | n/a |
| research / random / research / random | random | 42–51 (10/10) | 2 / 1 / 7 / 0 | 9/10 |
| random / research / random / research | random | 42–51 (10/10) | 1 / 4 / 0 / 5 | 9/10 |
| random / random / random / random | high-budget TAG MCTS | 42–51 (10/10) | 5 / 3 / 2 / 0 | n/a |
| research / random / research / random | high-budget TAG MCTS | 42–51 (10/10) | 4 / 2 / 4 / 0 | 8/10 |

In three of the all-random-setup/all-random-play games, TAG assigned a winner at its turn limit without anyone reaching the usual victory-point threshold.

Across the two mixed-setup conditions with random play, research-setup players won 18 of 20 games. Swapping which seats received research setup helps check for a seat-order advantage. In the high-budget MCTS condition, research-setup seats won 8 of 10 games, but seats 0 and 2 also won 7 of 10 games in the all-random-setup/high-budget control. Without a high-budget run swapping the research seats, the difference of one win cannot isolate a placement effect from seat advantage or sampling variation. Reusing seeds aids reproducibility but does not guarantee identical future dice sequences once games diverge.

The counts come from completed `metrics/out/catan-<configuration>-seed-<seed>.json` files, using `outcome.playerResults` to identify winners. The configuration names are `all-random-random-play`, `mixed-random-play`, `swapped-mixed-random-play`, `all-random-highbudget-play`, and `mixed-highbudget-play`. The `-setup.json` files contain pre-roll checkpoints, not game outcomes. These figures reflect the completed outcome files for all five conditions.

## Conclusion

The completed random-play experiments suggest that the research placement algorithm can provide an advantage: players using it won 18 of 20 games across both seat assignments. The high-budget results are less conclusive: research-setup seats won 8 of 10 mixed games, but the same seats won 7 of 10 control games with entirely random setup. The sample is small, and I did not run a swapped-seat high-budget condition, so I cannot make a definitive claim that the setup algorithm improves performance under strong play. Although I ran out of time to finish the longer runs before the project deadline, they subsequently completed; the table above reports the final outcomes. The final version of this writeup will be at `python-agent/FinalProjectWriteup.md` in my repository: https://github.com/tyguyreeses/catan_player/blob/master/python-agent/FinalProjectWriteup.md.

## Time Log

11/28 - 2 hrs
12/5 - 3 hrs
12/6 - 1 hr
12/14 - 2 hr
12/16 - 3 hrs
12/17 - 6 hrs
12/18 - 30 minutes

Total: 17.5 hrs


