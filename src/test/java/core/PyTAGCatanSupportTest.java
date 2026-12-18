package core;

import games.GameType;
import org.json.simple.JSONArray;
import org.json.simple.JSONObject;
import org.json.simple.parser.JSONParser;
import org.junit.Test;
import players.python.PythonAgent;

import java.util.List;

import static org.junit.Assert.*;

public class PyTAGCatanSupportTest {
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
