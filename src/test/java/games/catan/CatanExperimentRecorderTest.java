package games.catan;

import core.Game;
import core.actions.AbstractAction;
import core.CoreConstants;
import core.actions.DoNothing;
import static core.CoreConstants.DefaultGamePhase.Main;
import games.GameType;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import org.json.simple.JSONObject;
import org.json.simple.JSONArray;
import org.json.simple.parser.JSONParser;
import java.nio.file.Files;
import players.simple.RandomPlayer;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class CatanExperimentRecorderTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    @Test
    public void boardCapturedOnceAfterAllEightPlacements() {
        Game game = GameType.Catan.createGameInstance(4, 42);
        game.reset(List.of(new RandomPlayer(), new RandomPlayer(), new RandomPlayer(), new RandomPlayer()));
        CatanGameState state = (CatanGameState) game.getGameState();
        CatanForwardModel model = (CatanForwardModel) game.getForwardModel();
        CatanExperimentRecorder recorder = new CatanExperimentRecorder(Path.of("unused.json"), Map.of());
        int[] expected = {0, 1, 2, 3, 3, 2, 1, 0};
        for (int n = 0; n < 8; n++) {
            int player = state.getCurrentPlayer();
            assertEquals(expected[n], player);
            AbstractAction action = model.computeAvailableActions(state).get(0);
            Object phase = state.getGamePhase();
            model.next(state, action);
            recorder.afterAction(state, action, phase, player, 42);
            assertEquals(n + 1, recorder.placementCount());
            if (n < 7) assertNull(recorder.completedBoard());
        }
        Map<String, Object> board = recorder.completedBoard();
        assertNotNull(board);
        assertEquals(8, ((List<?>) board.get("vertices")).stream()
                .filter(v -> (int) ((Map<?, ?>) v).get("owner") >= 0).count());
        assertEquals(8, ((List<?>) board.get("roads")).stream()
                .filter(r -> (int) ((Map<?, ?>) r).get("owner") >= 0).count());
        for (int n = 0; n < 8; n++) {
            Map<String, Object> p = recorder.placements().get(n);
            assertEquals(expected[n], p.get("playerId"));
            assertEquals(n < 4 ? 1 : 2, p.get("placementNumberForPlayer"));
        }
    }

    @Test
    public void capturesBoardWhenSetupRollEntersRobberPhase() {
        for (int seed = 0; seed < 25; seed++) {
            Game game = GameType.Catan.createGameInstance(4, seed);
            game.reset(List.of(new RandomPlayer(), new RandomPlayer(), new RandomPlayer(), new RandomPlayer()));
            CatanGameState state = (CatanGameState) game.getGameState();
            CatanForwardModel model = (CatanForwardModel) game.getForwardModel();
            CatanExperimentRecorder recorder = new CatanExperimentRecorder(Path.of("unused.json"), Map.of());
            for (int n = 0; n < 8; n++) {
                AbstractAction action = model.computeAvailableActions(state).get(0);
                Object phase = state.getGamePhase();
                int player = state.getCurrentPlayer();
                model.next(state, action);
                recorder.afterAction(state, action, phase, player, seed);
            }
            if (state.getGamePhase() == CatanGameState.CatanGamePhase.Robber) {
                assertNotNull(recorder.completedBoard());
                assertEquals(8, recorder.placementCount());
                return;
            }
        }
        fail("Expected at least one first roll of seven among 25 fixed seeds");
    }

    @Test
    public void reportIncludesCombinedScoresAndFinalPartialTurn() throws Exception {
        Game game = GameType.Catan.createGameInstance(4, 18);
        game.reset(List.of(new RandomPlayer(), new RandomPlayer(), new RandomPlayer(), new RandomPlayer()));
        CatanGameState state = (CatanGameState) game.getGameState();
        CatanForwardModel model = (CatanForwardModel) game.getForwardModel();
        Path output = temporary.getRoot().toPath().resolve("episode.json");
        CatanExperimentRecorder recorder = new CatanExperimentRecorder(output, Map.of("controlPolicy", "test"));
        for (int n = 0; n < 8; n++) {
            AbstractAction action = model.computeAvailableActions(state).get(0);
            Object phase = state.getGamePhase();
            int player = state.getCurrentPlayer();
            model.next(state, action);
            recorder.afterAction(state, action, phase, player, 18);
        }
        assertFalse(Files.exists(output));
        state.setGamePhase(Main);
        state.setTurnOwner(0);
        state.scores[0] = 8;
        state.scores[1] = 9;
        state.victoryPoints[0] = 2;
        AbstractAction finish = model.computeAvailableActions(state).stream()
                .filter(a -> a instanceof DoNothing).findFirst().orElseThrow();
        model.next(state, finish);
        recorder.afterAction(state, finish, Main, 0, 18);
        JSONObject report = (JSONObject) new JSONParser().parse(Files.readString(output));
        assertEquals(8, ((JSONArray) report.get("placements")).size());
        JSONObject board = (JSONObject) report.get("boardAfterSetup");
        assertEquals(8, ((JSONArray) board.get("roads")).stream()
                .filter(r -> ((Number) ((JSONObject) r).get("owner")).intValue() >= 0).count());
        JSONObject outcome = (JSONObject) report.get("outcome");
        assertEquals(0L, outcome.get("thresholdWinnerId"));
        assertEquals(1L, outcome.get("totalTurns"));
        assertEquals(0L, outcome.get("completedTurns"));
        assertEquals(true, outcome.get("finalTurnIncomplete"));
        JSONObject first = (JSONObject) ((JSONArray) outcome.get("scores")).get(0);
        assertEquals(10.0, ((Number) first.get("finalScore")).doubleValue(), 0.0);
        assertEquals(2L, first.get("victoryPointCards"));
        assertEquals("WIN_GAME", ((JSONArray) outcome.get("playerResults")).get(0));
    }

    @Test
    public void victoryPointCardsDetermineActualThresholdWinner() {
        Game game = GameType.Catan.createGameInstance(4, 18);
        game.reset(List.of(new RandomPlayer(), new RandomPlayer(), new RandomPlayer(), new RandomPlayer()));
        CatanGameState state = (CatanGameState) game.getGameState();
        CatanForwardModel model = (CatanForwardModel) game.getForwardModel();
        for (int n = 0; n < 8; n++)
            model.next(state, model.computeAvailableActions(state).get(0));
        state.setGamePhase(Main);
        state.setTurnOwner(0);
        state.scores[0] = 8;
        state.scores[1] = 9;
        state.victoryPoints[0] = 2;
        model.next(state, model.computeAvailableActions(state).stream()
                .filter(a -> a instanceof DoNothing).findFirst().orElseThrow());
        assertEquals(CoreConstants.GameResult.WIN_GAME, state.getPlayerResults()[0]);
        assertEquals(CoreConstants.GameResult.LOSE_GAME, state.getPlayerResults()[1]);
        assertEquals(10.0, state.getGameScore(0) + state.getVictoryPoints()[0], 0.0);
    }
}
