package games.catan;

import core.AbstractGameState;
import core.components.Edge;
import core.interfaces.IStateFeatureJSON;
import games.catan.components.Building;
import games.catan.components.CatanTile;
import org.json.simple.JSONObject;

import java.util.*;

/** Public board geometry and occupancy for setup decisions. No deck or RNG state is exported. */
public class CatanSetupObservation implements IStateFeatureJSON {
    /** Graph component IDs are process-global; canonical IDs are assigned by sorted tile coordinate and local slot. */
    public static Map<Integer, Integer> vertexIds(CatanGameState state) { return canonicalIds(state, true); }
    public static Map<Integer, Integer> edgeIds(CatanGameState state) { return canonicalIds(state, false); }

    private static List<CatanTile> sortedTiles(CatanGameState state) {
        List<CatanTile> tiles = new ArrayList<>(state.getTiles());
        tiles.sort(Comparator.comparingInt((CatanTile t) -> t.hex.r()).thenComparingInt(t -> t.hex.q()));
        return tiles;
    }

    private static Map<Integer, Integer> canonicalIds(CatanGameState state, boolean vertices) {
        Map<Integer, Integer> ids = new LinkedHashMap<>();
        for (CatanTile tile : sortedTiles(state))
            for (int i = 0; i < 6; i++) {
                int id = vertices ? tile.getVertexID(i) : tile.getEdgeID(i);
                if (id >= 0 && !ids.containsKey(id)) ids.put(id, ids.size());
            }
        return ids;
    }

    public static Map<String, Object> board(CatanGameState state) {
        Map<Integer, Integer> vertexIndex = vertexIds(state), edgeIndex = edgeIds(state);
        List<Map<String, Object>> tiles = new ArrayList<>();
        Map<Integer, Map<String, Object>> vertices = new TreeMap<>();
        Map<Integer, Map<String, Object>> roads = new TreeMap<>();
        for (CatanTile tile : state.getTiles()) {
            List<Integer> vertexIds = new ArrayList<>(), edgeIds = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                int vertexId = tile.getVertexID(i), edgeId = tile.getEdgeID(i);
                vertexIds.add(vertexIndex.getOrDefault(vertexId, -1));
                edgeIds.add(edgeIndex.getOrDefault(edgeId, -1));
                if (vertexId >= 0) {
                    Building building = (Building) state.getGraph().getNodeByID(vertexId);
                    Map<String, Object> v = new LinkedHashMap<>();
                    v.put("id", vertexIndex.get(vertexId));
                    v.put("owner", building.getOwnerId());
                    v.put("type", building.getOwnerId() < 0 ? null : building.getBuildingType().name());
                    v.put("port", building.getHarbour() == null ? null : building.getHarbour().name());
                    vertices.put(vertexIndex.get(vertexId), v);
                    Edge edge = building.getEdgeByID(edgeId);
                    if (edge != null) {
                        Map<String, Object> r = new LinkedHashMap<>();
                        r.put("id", edgeIndex.get(edgeId));
                        r.put("owner", edge.getOwnerId());
                        roads.put(edgeIndex.get(edgeId), r);
                    }
                }
            }
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("q", tile.hex.q());
            t.put("r", tile.hex.r());
            t.put("type", tile.getTileType().name());
            t.put("number", tile.getNumber());
            t.put("vertexIds", vertexIds);
            t.put("edgeIds", edgeIds);
            tiles.add(t);
        }
        tiles.sort(Comparator.comparingInt((Map<String, Object> t) -> (int) t.get("r"))
                .thenComparingInt(t -> (int) t.get("q")));
        Map<String, Object> board = new LinkedHashMap<>();
        board.put("tiles", tiles);
        board.put("vertices", new ArrayList<>(vertices.values()));
        board.put("roads", new ArrayList<>(roads.values()));
        return board;
    }

    /** Versioned search-only extension: public road endpoints derived from TAG graph adjacency. */
    @SuppressWarnings("unchecked")
    public static Map<String, Object> searchBoard(CatanGameState state) {
        Map<String, Object> board = board(state);
        Map<Integer, SortedSet<Integer>> endpoints = new HashMap<>();
        Map<Integer, Integer> vertexIndex = vertexIds(state), edgeIndex = edgeIds(state);
        for (CatanTile tile : state.getTiles()) {
            for (int i = 0; i < 6; i++) {
                int rawVertex = tile.getVertexID(i);
                if (rawVertex < 0) continue;
                Building building = (Building) state.getGraph().getNodeByID(rawVertex);
                for (Edge edge : building.getEdges()) {
                    Integer edgeId = edgeIndex.get(edge.getComponentID());
                    if (edgeId != null)
                        endpoints.computeIfAbsent(edgeId, ignored -> new TreeSet<>()).add(vertexIndex.get(rawVertex));
                }
            }
        }
        for (Map<String, Object> road : (List<Map<String, Object>>) board.get("roads")) {
            int id = (int) road.get("id");
            SortedSet<Integer> vertices = endpoints.getOrDefault(id, new TreeSet<>());
            if (vertices.size() != 2) throw new IllegalStateException("Road " + id + " has " + vertices.size() + " endpoints");
            road.put("endpointVertexIds", new ArrayList<>(vertices));
        }
        return board;
    }

    @Override
    public String getObservationJson(AbstractGameState gameState, int playerId) {
        CatanGameState state = (CatanGameState) gameState;
        Map<String, Object> observation = new LinkedHashMap<>();
        observation.put("schemaVersion", 1);
        observation.put("playerId", playerId);
        observation.put("turnOwner", state.getTurnOwner());
        observation.put("phase", state.getGamePhase().toString());
        observation.put("round", state.getRoundCounter());
        observation.put("board", board(state));
        return JSONObject.toJSONString(observation);
    }
}
