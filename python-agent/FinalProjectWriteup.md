I felt like Settlers of Catan is a very luck-based game and that the biggest strategic decision was your initial settlement placement. As long as you didn’t play poorly, a better initial setup had a much larger impact on the final outcome of the game than good strategy.

I wanted to design an algorithm that would place settlements in the most optimal position according to research I did learning from professional Catan players: prioritizing strategies like pip count, resource coverage, combinations like ore wheat sheep, brick/wood, road direction, and trading posts. These features would indicate which next move to explore, and then the final simulated result of all players performing these optimal actions would be scored separately. Then the player would receive additional bonuses for having additional space around them, etc. and penalties for opponents having strong positions or being hemmed into a corner.

I utilized the TAG implementation of settlers of catan and modified it to allow this type of scoring. I wanted to utilize their built in MCTS to compare my settlement placement algorithm with random and weaker MCTS agents to see if players with optimal starting locations compared to random starting locations would have a larger win percentage than players all with optimal starting locations and differing levels of strategy. I also wanted to play around with multiple combinations of these strategies.

Below, I’ve outlined my findings:

## Experiment design and preliminary results

I am comparing four-seat games on the same ten input seeds (42–51) under five configurations. The setup policies control both settlement-and-road placements; playing policies control subsequent decisions. Seats are numbered 0–3, in placement order 0, 1, 2, 3, 3, 2, 1, 0. The research setup policy uses public-board TAG-backed multiplayer MCTS (version `setup-multiplayer-uct-v4`, 256 simulations per real placement), scoring completed eight-placement boards using pips, resource coverage, and road expansion prospects. The high-budget playing policy, where used, is TAG MCTS from `json/players/gameSpecific/Catan/Catan_HiBudget.json`. These are separate search agents: the research algorithm does not play the remainder of a game.

Completed results so far (seeds 42–51; only full-game outcome files count):

- **All-random baseline:** All four players used random setup and random play. All 10 games finished. Wins by seat 0, 1, 2, and 3: 2, 2, 2, and 4. In three games, TAG assigned a winner at its turn limit without anyone reaching the usual victory-point threshold.
- **Research setup at seats 0 and 2, random setup at seats 1 and 3:** Everyone played randomly afterward. All 10 games finished. Wins by seat: 2, 1, 7, and 0. The research-setup seats won 9 of 10 games.
- **Research setup at seats 1 and 3, random setup at seats 0 and 2:** Everyone played randomly afterward. All 10 games finished. Wins by seat: 1, 4, 0, and 5. The research-setup seats won 9 of 10 games.
- **All-random setup, high-budget TAG MCTS play:** Six of 10 games have finished (seeds 42–47). Wins by seat: 3, 2, 1, and 0. The other four games have no recorded outcomes yet.
- **Research setup at seats 0 and 2, random setup at seats 1 and 3, high-budget TAG MCTS play for everyone:** Eight of 10 games have finished (seeds 42–49). Wins by seat: 3, 2, 3, and 0. Research-setup seats won 6 of 8 games; random-setup seats won 2. The other two games have no recorded outcomes yet.

Across the two complete mixed-setup conditions with random play, research-setup players won 18 of 20 games. Swapping which seats received research setup helps check for a seat-order advantage. This is promising evidence within these specific conditions, but it does not yet show that setup matters more than playing strategy: the two high-budget MCTS conditions are incomplete, and the same ten seeds are reused across conditions. Reusing seeds aids reproducibility but does not guarantee identical future dice sequences once games diverge.

The counts come from completed `metrics/out/catan-<configuration>-seed-<seed>.json` files, using `outcome.playerResults` to identify winners. The configuration names are `all-random-random-play`, `mixed-random-play`, `swapped-mixed-random-play`, `all-random-highbudget-play`, and `mixed-highbudget-play`. The `-setup.json` files contain pre-roll checkpoints, not game outcomes. This is a snapshot rather than an automatically updating report.

## Conclusion

The completed random-play experiments suggest that the research placement algorithm can provide a meaningful advantage: players using it won 18 of 20 games across the two seat assignments. That result is encouraging. Research-setup players have also won 6 of the 8 completed mixed-setup games in which everyone played high-budget MCTS, but the available evidence is not enough to determine how much of the advantage persists under that stronger playing policy. I ran out of time to finish those longer runs before the project deadline, so I cannot claim a definitive result for that comparison. The final version of this writeup will be at `python-agent/FinalProjectWriteup.md` in my repository: https://github.com/tyguyreeses/catan_player/blob/master/python-agent/FinalProjectWriteup.md.

## Time Log

11/28 - 2 hrs
12/5 - 3 hrs
12/6 - 1 hr
12/14 - 2 hr
12/16 - 3 hrs
12/17 - 6 hrs

Total: 17 hrs


