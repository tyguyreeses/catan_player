package games.catan;

import core.actions.AbstractAction;
import core.actions.DoNothing;
import games.catan.actions.setup.PlaceSettlementWithRoad;
import games.catan.components.CatanTile;
import org.json.simple.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

import static core.CoreConstants.DefaultGamePhase.Main;
import static games.catan.CatanGameState.CatanGamePhase.Setup;

/** One recorder per PyTAG episode. Never exposed in policy observations. */
public class CatanExperimentRecorder {
    private final Path output;
    private final Object metadata;
    private final List<Map<String, Object>> placements = new ArrayList<>();
    private final int[] placementsByPlayer = new int[4];
    private Map<String, Object> boardAfterSetup;
    private int totalTurns, completedTurns, decisions;
    private Integer thresholdWinnerId;
    private boolean written;

    int placementCount() { return placements.size(); }
    Map<String, Object> completedBoard() { return boardAfterSetup; }
    List<Map<String, Object>> placements() { return List.copyOf(placements); }

    public Map<String, Object> setupCheckpoint(long seed) {
        if (placements.size() != 8 || boardAfterSetup == null)
            throw new IllegalStateException("Setup is not complete");
        Map<String, Object> checkpoint = new LinkedHashMap<>();
        checkpoint.put("schemaVersion", 1);
        checkpoint.put("gameSeed", seed);
        checkpoint.put("experiment", metadata);
        checkpoint.put("placements", placements());
        checkpoint.put("boardAfterSetup", boardAfterSetup);
        return checkpoint;
    }

    public CatanExperimentRecorder(Path output, Object metadata) {
        this.output = output;
        this.metadata = metadata;
    }

    /** Call after a successfully applied action, using the pre-action phase and acting player. */
    public void afterAction(CatanGameState state, AbstractAction action, Object priorPhase, int priorPlayer, long gameSeed) {
        if (written) throw new IllegalStateException("Episode already saved");
        decisions++;
        if (priorPhase == Setup) {
            if (!(action instanceof PlaceSettlementWithRoad placement))
                throw new IllegalStateException("Unexpected setup action: " + action);
            if (placement.player < 0 || placement.player >= placementsByPlayer.length || placements.size() >= 8)
                throw new IllegalStateException("Invalid four-seat setup placement");
            CatanTile tile = state.getTile(placement.hex);
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("order", placements.size() + 1);
            p.put("playerId", placement.player);
            p.put("placementNumberForPlayer", ++placementsByPlayer[placement.player]);
            p.put("settlementVertexId", CatanSetupObservation.vertexIds(state).get(tile.getVertexID(placement.vertex)));
            p.put("roadEdgeId", CatanSetupObservation.edgeIds(state).get(tile.getEdgeID(placement.edge)));
            p.put("hexQ", placement.hex.q());
            p.put("hexR", placement.hex.r());
            p.put("vertex", placement.vertex);
            p.put("edge", placement.edge);
            placements.add(p);
            if (state.getGamePhase() != Setup) {
                if (placements.size() != 8) throw new IllegalStateException("Setup ended without eight placements");
                boardAfterSetup = CatanSetupObservation.board(state);
                totalTurns = 1; // first main turn starts during the setup-to-main transition
            }
        } else {
            boolean thresholdReached = !state.isNotTerminal() && state.getGameScore(priorPlayer)
                    + state.getVictoryPoints()[priorPlayer] >= ((CatanParameters) state.getGameParameters()).points_to_win;
            if (thresholdReached) thresholdWinnerId = priorPlayer;
            if (priorPhase == Main && action instanceof DoNothing && !thresholdReached) {
                completedTurns++;
                if (state.isNotTerminal()) totalTurns++;
            }
        }
        if (!state.isNotTerminal()) write(state, gameSeed);
    }

    private void write(CatanGameState state, long gameSeed) {
        if (placements.size() != 8 || boardAfterSetup == null)
            throw new IllegalStateException("Cannot report a game without completed setup");
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("schemaVersion", 1);
        report.put("gameSeed", gameSeed);
        report.put("diceSeed", ((CatanParameters) state.getGameParameters()).diceSeed);
        report.put("experiment", metadata);
        report.put("placements", placements);
        report.put("boardAfterSetup", boardAfterSetup);
        List<Map<String, Object>> scores = new ArrayList<>();
        List<String> results = new ArrayList<>();
        int[] vp = state.getVictoryPoints();
        for (int player = 0; player < state.getNPlayers(); player++) {
            Map<String, Object> score = new LinkedHashMap<>();
            score.put("playerId", player);
            score.put("baseScore", state.getGameScore(player));
            score.put("victoryPointCards", vp[player]);
            score.put("finalScore", state.getGameScore(player) + vp[player]);
            scores.add(score);
            results.add(state.getPlayerResults()[player].name());
        }
        Map<String, Object> outcome = new LinkedHashMap<>();
        outcome.put("playerResults", results);
        outcome.put("scores", scores);
        outcome.put("thresholdWinnerId", thresholdWinnerId);
        outcome.put("totalTurns", totalTurns);
        outcome.put("completedTurns", completedTurns);
        outcome.put("finalTurnIncomplete", totalTurns > completedTurns);
        outcome.put("decisions", decisions);
        report.put("outcome", outcome);
        try {
            Path absolute = output.toAbsolutePath();
            Files.createDirectories(absolute.getParent());
            if (Files.exists(absolute)) throw new java.nio.file.FileAlreadyExistsException(absolute.toString());
            Path temporary = Files.createTempFile(absolute.getParent(), "catan-", ".tmp");
            try {
                Files.writeString(temporary, JSONObject.toJSONString(report), StandardCharsets.UTF_8);
                try {
                    Files.move(temporary, absolute, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(temporary, absolute);
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Could not save Catan experiment: " + output, e);
        }
        written = true;
    }
}
