package games.catan;

import core.AbstractForwardModel;
import core.actions.AbstractAction;
import games.catan.actions.setup.PlaceSettlementWithRoad;
import games.catan.components.CatanTile;
import org.json.simple.JSONValue;

import java.util.*;

/** Disposable setup-only TAG branch tree. Never owns or steps the live PyTAG state. */
public final class CatanSetupSearch {
    private static final int MAX_NODES = 2048;
    private final AbstractForwardModel model;
    private final Map<Integer, CatanGameState> nodes = new HashMap<>();
    private final Map<Integer, Map<Integer, Integer>> firstVertices = new HashMap<>();
    private int nextHandle = 1;

    public CatanSetupSearch(CatanGameState live, AbstractForwardModel model) {
        this(live, model, null);
    }

    /** Prior first placements must come from the live episode's action history after second placements begin. */
    public CatanSetupSearch(CatanGameState live, AbstractForwardModel model, Map<Integer, Integer> recordedFirst) {
        if (live.getGamePhase() != CatanGameState.CatanGamePhase.Setup)
            throw new IllegalStateException("Search requires setup");
        this.model = model;
        Map<Integer, Integer> first = new LinkedHashMap<>();
        Map<Integer, Integer> vertices = CatanSetupObservation.vertexIds(live);
        for (int player = 0; player < live.getNPlayers(); player++) {
            int owner = player;
            List<Integer> occupied = live.getTiles().stream()
                    .flatMap(tile -> java.util.stream.IntStream.range(0, 6)
                            .mapToObj(tile::getVertexID))
                    .distinct().filter(id -> id >= 0)
                    .filter(id -> ((games.catan.components.Building) live.getGraph().getNodeByID(id)).getOwnerId() == owner)
                    .map(vertices::get).toList();
            if (occupied.size() > 2 || (recordedFirst != null &&
                    (occupied.isEmpty() == recordedFirst.containsKey(player))))
                throw new IllegalStateException("First-placement history differs from setup board");
            if (!occupied.isEmpty()) {
                if (recordedFirst == null && occupied.size() > 1)
                    throw new IllegalStateException("First-placement history required after second placement");
                int id = recordedFirst == null ? occupied.get(0) : recordedFirst.get(player);
                if (!occupied.contains(id)) throw new IllegalStateException("First settlement is not owned by seat " + player);
                first.put(player, id);
            }
        }
        nodes.put(0, (CatanGameState) live.copy(live.getCurrentPlayer()));
        firstVertices.put(0, first);
    }

    public String observe(int handle) {
        CatanGameState state = node(handle);
        boolean terminal = state.getGamePhase() != CatanGameState.CatanGamePhase.Setup;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schemaVersion", 2);
        result.put("handle", handle);
        result.put("terminalSetup", terminal);
        result.put("playerId", terminal ? null : state.getCurrentPlayer());
        result.put("board", CatanSetupObservation.searchBoard(state));
        result.put("firstSettlementVertexIds", firstVertices.get(handle));
        List<Map<String, Object>> choices = new ArrayList<>();
        if (!terminal) {
            Map<Integer, Integer> vertices = CatanSetupObservation.vertexIds(state);
            Map<Integer, Integer> edges = CatanSetupObservation.edgeIds(state);
            List<AbstractAction> actions = model.computeAvailableActions(state);
            for (int i = 0; i < actions.size(); i++) {
                if (!(actions.get(i) instanceof PlaceSettlementWithRoad p))
                    throw new IllegalStateException("Expected flat setup actions");
                CatanTile tile = state.getTile(p.hex);
                Map<String, Object> choice = new LinkedHashMap<>();
                choice.put("index", i);
                choice.put("playerId", p.player);
                choice.put("settlementVertexId", vertices.get(tile.getVertexID(p.vertex)));
                choice.put("roadEdgeId", edges.get(tile.getEdgeID(p.edge)));
                choices.add(choice);
            }
        }
        result.put("choices", choices);
        return JSONValue.toJSONString(result);
    }

    public int branch(int handle, int index) {
        CatanGameState parent = node(handle);
        if (parent.getGamePhase() != CatanGameState.CatanGamePhase.Setup)
            throw new IllegalStateException("Setup already complete");
        List<AbstractAction> actions = model.computeAvailableActions(parent);
        if (index < 0 || index >= actions.size() || !(actions.get(index) instanceof PlaceSettlementWithRoad))
            throw new IndexOutOfBoundsException("Invalid setup index: " + index);
        if (nodes.size() >= MAX_NODES) throw new IllegalStateException("Setup search node limit exceeded");
        PlaceSettlementWithRoad placement = (PlaceSettlementWithRoad) actions.get(index);
        Map<Integer, Integer> first = new LinkedHashMap<>(firstVertices.get(handle));
        if (!first.containsKey(placement.player)) {
            CatanTile tile = parent.getTile(placement.hex);
            first.put(placement.player, CatanSetupObservation.vertexIds(parent).get(tile.getVertexID(placement.vertex)));
        }
        CatanGameState child = (CatanGameState) parent.copy(parent.getCurrentPlayer());
        // Action descriptors refer to canonical positions, not to mutable component instances.
        model.next(child, placement);
        int id = nextHandle++;
        nodes.put(id, child);
        firstVertices.put(id, first);
        return id;
    }

    /** Release a temporary rollout branch; retained tree ancestors must not be released. */
    public void release(int handle) {
        if (handle == 0 || nodes.remove(handle) == null)
            throw new IllegalArgumentException("Unknown or root setup node " + handle);
        firstVertices.remove(handle);
    }

    private CatanGameState node(int handle) {
        CatanGameState state = nodes.get(handle);
        if (state == null) throw new IllegalArgumentException("Unknown or closed setup node " + handle);
        return state;
    }

    public void close() { nodes.clear(); firstVertices.clear(); }
}
