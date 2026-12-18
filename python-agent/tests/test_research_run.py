import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock

from catan_agent.research_run import route_action
from catan_agent.setup_preview import write_preview


class ResearchRunTest(unittest.TestCase):
    def test_two_independent_policies_per_seat_and_all_non_setup_phases(self):
        setup_names = ["research", "random", "tag-mcts", "production"]
        play_names = ["tag-mcts", "random", "baseline", "tag-mcts"]
        setup_agents = [Mock(choose=Mock(return_value=3)), Mock(choose=Mock(return_value=4)),
                        None, Mock(choose=Mock(return_value=5))]
        play_agents = [None, Mock(randrange=Mock(return_value=1)),
                       Mock(choose=Mock(return_value=2)), None]
        java = Mock(chooseCatanMCTSAction=Mock(return_value=6))
        for phase in ("Setup", "Main", "Robber", "Discard", "Trade", "Steal"):
            for seat in range(4):
                result = route_action(seat, {"phase": phase}, [{"index": 0}], ["Build"] * 8,
                                      setup_names, play_names, setup_agents, play_agents, java)
                self.assertEqual(result, ([3, 4, 6, 5] if phase == "Setup" else [6, 1, 2, 6])[seat])
        java.chooseCatanMCTSAction.assert_any_call(2, "setup")
        java.chooseCatanMCTSAction.assert_any_call(0, "play")
        self.assertEqual(setup_agents[0].choose.call_count, 1)

    def test_slideshow_holds_final_frame_and_never_rolls_dice(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            frames = []
            for i, seat in enumerate((0, 1, 2, 3, 3, 2, 1, 0), 1):
                image = root / f"{i}.png"
                image.write_bytes(b"png")
                frames.append({"image": str(image), "seat": seat, "method": "research",
                               "settlementVertexId": i, "roadEdgeId": i + 10})
            target = root / "setup.html"
            write_preview(target, frames, 1250)
            page = target.read_text()
            self.assertIn('const delay=1250', page)
            self.assertIn('Placement 8/8', page)
            self.assertIn('before the first dice roll', page)
            self.assertIn('else stop()', page)
            with self.assertRaises(FileExistsError):
                write_preview(target, frames, 1250)
            with self.assertRaises(ValueError):
                write_preview(root / "short.html", frames[:7], 1250)


if __name__ == "__main__":
    unittest.main()
