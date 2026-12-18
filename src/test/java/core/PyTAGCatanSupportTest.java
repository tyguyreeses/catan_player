package core;

import games.GameType;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import players.python.PythonAgent;

import java.util.List;

import static org.junit.Assert.*;

public class PyTAGCatanSupportTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private PyTAG env(long seed) throws Exception {
        return new PyTAG(GameType.Catan, null,
                List.of(new PythonAgent(), new PythonAgent(), new PythonAgent(), new PythonAgent()), seed, true);
    }

    @Test
    public void flatActionsMatchDescriptionsAndRejectInvalidIndices() throws Exception {
        PyTAG env = env(42);
        env.reset();
        assertEquals(env.getActions().size(), env.getActionMask().length);
        JSONArray choices = (JSONArray) new JSONParser().parse(env.getCatanSetupActionsJson());
        assertEquals(env.getActions().size(), choices.size());
        JSONObject setup = (JSONObject) new JSONParser().parse(env.getObservationJson());
        JSONObject board = (JSONObject) setup.get("board");
        JSONObject first = (JSONObject) choices.get(0);
        long vertexId = ((Number) first.get("settlementVertexId")).longValue();
        long roadId = ((Number) first.get("roadEdgeId")).longValue();
        assertTrue(((JSONArray) board.get("vertices")).stream()
                .anyMatch(v -> ((Number) ((JSONObject) v).get("id")).longValue() == vertexId));
        assertTrue(((JSONArray) board.get("roads")).stream()
                .anyMatch(r -> ((Number) ((JSONObject) r).get("id")).longValue() == roadId));
        assertFalse(setup.containsKey("devCards"));
        assertFalse(setup.containsKey("diceRnd"));
        assertThrows(IndexOutOfBoundsException.class, () -> env.step(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> env.step(env.getActionMask().length));
        for (int i = 0; i < 8; i++) {
            assertEquals(env.getActions().size(), ((JSONArray) new JSONParser().parse(env.getCatanSetupActionsJson())).size());
            env.step(0);
        }
        JSONObject observation = (JSONObject) new JSONParser().parse(env.getObservationJson());
        assertNotEquals("Setup", observation.get("phase"));
        assertEquals(0, ((JSONArray) new JSONParser().parse(env.getCatanSetupActionsJson())).size());
    }

    @Test
    public void hypotheticalSetupBranchesDoNotAdvanceLiveEpisode() throws Exception {
        PyTAG env = env(123);
        env.reset();
        String before = env.getObservationJson();
        String actions = env.getCatanSetupActionsJson();
        JSONObject root = (JSONObject) new JSONParser().parse(env.startCatanSetupSearch());
        assertEquals(2L, root.get("schemaVersion"));
        assertEquals(((JSONArray) new JSONParser().parse(actions)).size(), ((JSONArray) root.get("choices")).size());
        JSONObject road = (JSONObject) ((JSONArray) ((JSONObject) root.get("board")).get("roads")).get(0);
        assertEquals(2, ((JSONArray) road.get("endpointVertexIds")).size());
        int childHandle = env.branchCatanSetupSearch(0, 0);
        int siblingHandle = env.branchCatanSetupSearch(0, 1);
        assertEquals(root, new JSONParser().parse(env.getCatanSetupSearchNodeJson(0)));
        JSONObject sibling = (JSONObject) new JSONParser().parse(env.getCatanSetupSearchNodeJson(siblingHandle));
        assertNotEquals(((JSONObject) sibling.get("board")),
                ((JSONObject) ((JSONObject) new JSONParser().parse(env.getCatanSetupSearchNodeJson(childHandle))).get("board")));
        JSONObject child = (JSONObject) new JSONParser().parse(env.getCatanSetupSearchNodeJson(childHandle));
        assertEquals(1L, child.get("playerId"));
        assertEquals(((JSONObject) ((JSONArray) root.get("choices")).get(0)).get("settlementVertexId"),
                ((JSONObject) child.get("firstSettlementVertexIds")).get("0"));
        assertEquals(before, env.getObservationJson());
        assertEquals(actions, env.getCatanSetupActionsJson());
        assertThrows(IndexOutOfBoundsException.class, () -> env.branchCatanSetupSearch(0, -1));
        assertThrows(IllegalArgumentException.class, () -> env.getCatanSetupSearchNodeJson(999));
        JSONObject current = child;
        for (int i = 1; i < 8; i++) {
            int handle = env.branchCatanSetupSearch(((Number) current.get("handle")).intValue(), 0);
            current = (JSONObject) new JSONParser().parse(env.getCatanSetupSearchNodeJson(handle));
            if (i == 2 || i == 3) assertEquals(3L, current.get("playerId"));
        }
        assertEquals(Boolean.TRUE, current.get("terminalSetup"));
        assertEquals(4, ((JSONObject) current.get("firstSettlementVertexIds")).size());
        JSONArray settlements = (JSONArray) ((JSONObject) current.get("board")).get("vertices");
        for (int p = 0; p < 4; p++) {
            final int owner = p;
            assertEquals(2, settlements.stream().filter(v -> ((Number) ((JSONObject) v).get("owner")).intValue() == owner).count());
        }
        assertFalse(current.containsKey("dice"));
        assertFalse(current.containsKey("devCards"));
        assertTrue(((JSONArray) current.get("choices")).isEmpty());
        assertEquals(before, env.getObservationJson());
        env.releaseCatanSetupSearchNode(siblingHandle);
        assertThrows(IllegalArgumentException.class, () -> env.getCatanSetupSearchNodeJson(siblingHandle));
        assertEquals(root, new JSONParser().parse(env.getCatanSetupSearchNodeJson(0)));
        assertThrows(IllegalArgumentException.class, () -> env.releaseCatanSetupSearchNode(0));
        env.closeCatanSetupSearch();
        assertThrows(IllegalStateException.class, () -> env.getCatanSetupSearchNodeJson(0));
        env.step(0);
        assertThrows(IllegalStateException.class, () -> env.getCatanSetupSearchNodeJson(childHandle));
        JSONObject fresh = (JSONObject) new JSONParser().parse(env.startCatanSetupSearch());
        assertEquals(1L, fresh.get("playerId"));
        assertEquals(1, ((JSONObject) fresh.get("firstSettlementVertexIds")).size());
        assertEquals(((JSONObject) ((JSONArray) root.get("choices")).get(0)).get("settlementVertexId"),
                ((JSONObject) fresh.get("firstSettlementVertexIds")).get("0"));
        env.closeCatanSetupSearch();
    }

    @Test
    public void searchDoesNotChangeRealGameDiceOrBoard() throws Exception {
        PyTAG searched = env(89), control = env(89);
        searched.reset(); control.reset();
        searched.startCatanSetupSearch();
        int child = searched.branchCatanSetupSearch(0, 0);
        searched.getCatanSetupSearchNodeJson(child);
        searched.closeCatanSetupSearch();
        for (int i = 0; i < 8; i++) {
            searched.step(0);
            control.step(0);
        }
        assertEquals(control.getObservationJson(), searched.getObservationJson());
    }

    @Test
    public void builtInMctsReturnsCurrentlyLegalSetupAndPlayingActions() throws Exception {
        String profile = "json/players/gameSpecific/Catan/Catan_HiBudget.json";
        PyTAG env = env(951);
        env.configureCatanMCTS(0, "setup", profile, 12);
        for (int seat = 0; seat < 4; seat++) env.configureCatanMCTS(seat, "play", profile, 30 + seat);
        env.reset();
        int setupIndex = env.chooseCatanMCTSAction(0, "setup");
        assertTrue(setupIndex >= 0 && setupIndex < env.getActions().size());
        env.step(setupIndex);
        for (int i = 1; i < 8; i++) env.step(0);
        int player = env.getPlayerID();
        int playIndex = env.chooseCatanMCTSAction(player, "play");
        assertTrue(playIndex >= 0 && playIndex < env.getActions().size());
        assertThrows(IllegalArgumentException.class, () -> env.chooseCatanMCTSAction(player, "setup"));
    }

    @Test
    public void secondPlacementSearchPreservesRealFirstSettlementIds() throws Exception {
        PyTAG env = env(314);
        env.reset();
        for (int i = 0; i < 5; i++) env.step(0); // seat 3 has already placed twice
        JSONObject root = (JSONObject) new JSONParser().parse(env.startCatanSetupSearch());
        assertEquals(2L, root.get("playerId"));
        assertEquals(4, ((JSONObject) root.get("firstSettlementVertexIds")).size());
        for (int i = 0; i < 3; i++) {
            int child = env.branchCatanSetupSearch(((Number) root.get("handle")).intValue(), 0);
            root = (JSONObject) new JSONParser().parse(env.getCatanSetupSearchNodeJson(child));
        }
        assertEquals(Boolean.TRUE, root.get("terminalSetup"));
        env.closeCatanSetupSearch();
    }

    @Test
    public void preRollCheckpointRendersAndResumesTheSameDiceSequence() throws Exception {
        PyTAG paused = env(915), normal = env(915);
        Path report = temporary.getRoot().toPath().resolve("result.json");
        Path png = temporary.getRoot().toPath().resolve("setup.png");
        paused.configureCatanExperiment(report.toString(), "{\"seats\":4}");
        paused.configureCatanPreRollCheckpoint();
        paused.reset(); normal.reset();
        Path firstFrame = temporary.getRoot().toPath().resolve("first-placement.png");
        for (int i = 0; i < 8; i++) {
            paused.step(0); normal.step(0);
            if (i == 0) {
                paused.saveCatanBoardPng(firstFrame.toString());
                assertNotNull(ImageIO.read(firstFrame.toFile()));
            }
        }
        assertTrue(paused.isCatanBeforeFirstRoll());
        assertEquals(0, paused.getActionMask().length);
        JSONObject checkpoint = (JSONObject) new JSONParser().parse(paused.getCatanSetupCheckpointJson());
        assertEquals(8, ((JSONArray) checkpoint.get("placements")).size());
        paused.saveCatanBoardPng(png.toString());
        assertNotNull(ImageIO.read(png.toFile()));
        assertThrows(java.nio.file.FileAlreadyExistsException.class, () -> paused.saveCatanBoardPng(png.toString()));
        assertThrows(IllegalStateException.class, () -> paused.step(0));
        paused.resumeCatanFirstRoll();
        assertFalse(paused.isCatanBeforeFirstRoll());
        assertEquals(normal.getObservationJson(), paused.getObservationJson());
        assertEquals(normal.getActionMask().length, paused.getActionMask().length);
        assertThrows(IllegalStateException.class, paused::resumeCatanFirstRoll);
    }

    @Test
    public void sameResetSeedProducesSameBoard() throws Exception {
        PyTAG a = env(89), b = env(89);
        a.reset(); b.reset();
        assertEquals(a.getSeed(), b.getSeed());
        assertEquals(a.getObservationJson(), b.getObservationJson());
        a.reset(); b.reset();
        assertEquals(a.getSeed(), b.getSeed());
        assertEquals(a.getObservationJson(), b.getObservationJson());
    }
}
