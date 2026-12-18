package core;

import core.actions.AbstractAction;
import core.actions.ActionSpace;
import core.actions.DoNothing;
import core.interfaces.IStateFeatureVector;
import core.interfaces.ITreeActionSpace;
import core.interfaces.IStateFeatureJSON;
import games.GameType;
import games.catan.CatanExperimentRecorder;
import games.catan.CatanForwardModel;
import games.catan.gui.CatanBoardView;
import players.PlayerFactory;
import players.mcts.MCTSPlayer;
import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import games.catan.CatanGameState;
import games.catan.CatanSetupObservation;
import games.catan.CatanSetupSearch;
import games.catan.actions.setup.PlaceSettlementWithRoad;
import games.catan.components.CatanTile;
import org.json.simple.parser.JSONParser;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import games.diamant.DiamantFeatures;
import games.loveletter.features.LLStateFeaturesReduced;
import games.powergrid.PowerGridFeatures;
import games.stratego.StrategoFeatures;
import games.sushigo.SGFeatures;
import games.tictactoe.TTTFeatures;
import org.json.simple.JSONObject;
import players.human.HumanGUIPlayer;
import players.python.PythonAgent;
import players.simple.RandomPlayer;
import utilities.ActionTreeNode;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;

enum FeatureExtractors {
    /* Every game implementing the RL interfaces should be registered here, PyTAG uses this to reference the correct features extractors and action spaces
    * In case that an interface is not implemented they can be set to null*/
  //  ExplodingKittens( ExplodingKittensFeatures.class, null),
    Catan(null, CatanSetupObservation.class),
    LoveLetter(LLStateFeaturesReduced.class, null),
    Stratego(StrategoFeatures.class, null),
    SushiGo(null, SGFeatures.class),
    TicTacToe(TTTFeatures.class, TTTFeatures.class),
    Diamant(DiamantFeatures.class, DiamantFeatures.class),
	PowerGrid(PowerGridFeatures.class, null); //gets both the JSON and Vector observation 
    Class<? extends IStateFeatureVector> stateFeatureVector;
    Class<? extends IStateFeatureJSON> stateFeatureJSON;
    FeatureExtractors(Class<? extends IStateFeatureVector> stateFeatureVector, Class<? extends IStateFeatureJSON> stateFeatureJSON) {
        this.stateFeatureVector = stateFeatureVector;
        this.stateFeatureJSON = stateFeatureJSON;
    }

    @Override
    public String toString() {
        return "name:" + this.name() + " vector:" + (this.stateFeatureVector != null) + " json:" + (this.stateFeatureJSON != null);
    }

    public IStateFeatureVector getStateFeatureVector() {
        if (stateFeatureVector == null) return null;
        try {
            return stateFeatureVector.newInstance();
        } catch (InstantiationException | IllegalAccessException e) {
            e.printStackTrace();
            return null;
        }
    }

    public IStateFeatureJSON getStateFeatureJSON() {
        if (stateFeatureJSON == null) return null;
        try {
            return stateFeatureJSON.newInstance();
        } catch (InstantiationException | IllegalAccessException e) {
            e.printStackTrace();
            return null;
        }
    }
}

public class PyTAG {
    private Game game;
    // root of the action tree
    private ActionTreeNode root;
    // list of leaf nodes
    private List<ActionTreeNode> leaves;
    private AbstractGameState gameState;
    private AbstractForwardModel forwardModel;
    private IStateFeatureVector stateVectoriser;
    private IStateFeatureJSON stateJSONiser;
    private List<AbstractPlayer> players;
    private int tick;
    private List<AbstractAction> availableActions;

    boolean isNormalized; // Bool for whether you want observations to be normalized

    private Random seedRandom; // Random used for setting the seed for each episode
    private long lastSeed;
    private CatanExperimentRecorder catanRecorder;
    private CatanSetupSearch catanSetupSearch;
    private Path catanReportPath;
    private Object catanReportMetadata;
    private final Map<Integer, Integer> firstSetupVertices = new LinkedHashMap<>();
    private final MCTSPlayer[] setupMCTS = new MCTSPlayer[4];
    private final MCTSPlayer[] playMCTS = new MCTSPlayer[4];
    private boolean catanPreRollCheckpoint;

    public static String getSupportedGames(){
        /* returns the supported games with the corresponding feature extractors */
        String supportedGames = "";
        for (FeatureExtractors fe : FeatureExtractors.values()) {
            supportedGames += fe.toString() + "\n";
//            System.out.println(fe);
        }
        return supportedGames;
    }

    public static String getSupportedGamesJSON(){
        /* returns the supported games with the corresponding feature extractors */
        JSONObject json = new JSONObject();
        for (FeatureExtractors fe : FeatureExtractors.values()) {
            JSONObject features = new JSONObject();
            features.put("vector", fe.stateFeatureVector != null);
            features.put("json", fe.stateFeatureJSON != null);
            json.put(fe.name(), features);
        }
        return json.toJSONString();
    }


    public PyTAG(GameType gameToPlay, String parameterConfigFile, List<AbstractPlayer> players, long seed, boolean isNormalized) throws Exception {

        // boolean randomizeParameters, List<IGameListener> listeners
        this.seedRandom = new Random(seed);
        this.isNormalized = isNormalized;
        this.players = players;
        this.stateVectoriser = FeatureExtractors.valueOf(gameToPlay.name()).getStateFeatureVector();
        this.stateJSONiser = FeatureExtractors.valueOf(gameToPlay.name()).getStateFeatureJSON();

        // Creating game instance (null if not implemented)
        if (parameterConfigFile != null) {
            AbstractParameters params = AbstractParameters.createFromFile(gameToPlay, parameterConfigFile);
            this.game = gameToPlay.createGameInstance(players.size(), seed, params);
        } else game = gameToPlay.createGameInstance(players.size(), seed);

        assert game != null;

        if (this.stateVectoriser == null && this.stateJSONiser == null){
            throw new Exception("Game does not implement the state feature vector or JSON interface");
        }
    }

    // --Wrappers for interface functions--

    // Gets observations in JSON
    public String getObservationJson() throws Exception {
        AbstractGameState gs = gameState.copy(gameState.getCurrentPlayer());
        if (stateJSONiser != null){
            return stateJSONiser.getObservationJson(gs, gs.getCurrentPlayer());
        }
        else throw new Exception("JSON feature extractor is not implemented");
    }

    // Gets the observation space as an integer
    public int getObservationSpace() {
        if (stateVectoriser != null){
            return stateVectoriser.names().length;
        }
        return 0; // dummy value
//        else throw new Exception("Function is not implemented");

    }

    public double[] getObservationVector() throws Exception {
        AbstractGameState gs = gameState.copy(gameState.getCurrentPlayer());
        if (stateVectoriser != null){
            return stateVectoriser.doubleVector(gs, gs.getCurrentPlayer());
        }
        else throw new Exception("Observation vectoriser function is not implemented");
    }

    // Gets the action space size as an integer
    public int getActionSpace(){
        return forwardModel instanceof ITreeActionSpace ? leaves.size() : availableActions.size();
    }

    // Gets the actions as an integer array
    public int[] getFixedActionSpace() {
        return new int[getActionSpace()];
    }

    // Gets the action mask as a boolean array
    public int[] getActionMask() {
        if (forwardModel != null && !(forwardModel instanceof ITreeActionSpace))
            return IntStream.range(0, availableActions.size()).map(i -> 1).toArray();
        return leaves.stream()
                .mapToInt(ActionTreeNode::getValue)
                .toArray();
    }

    // gets the whole action tree as an array (tree can be reconstructed using the getTreeShape() function)
    public int[] getActionTree() {
        if (!(forwardModel instanceof ITreeActionSpace))
            throw new UnsupportedOperationException("Flat action spaces have no action tree");
        return root.getActionMask();
    }

    // gets the action tree shape as a list of arrays
    public List getTreeShape(){
        if (!(forwardModel instanceof ITreeActionSpace))
            throw new UnsupportedOperationException("Flat action spaces have no action tree");
        return this.root.getTreeShape();
    }

    // Plays an action given an actionID
    public void executeAction(int actionID) throws Exception {
        closeCatanSetupSearch(); // Branch handles belong to the current live decision only.
        if (!(forwardModel instanceof ITreeActionSpace)) {
            if (actionID < 0 || actionID >= availableActions.size())
                throw new IndexOutOfBoundsException("Invalid action index: " + actionID);
            AbstractAction action = availableActions.get(actionID);
            Object phase = gameState.getGamePhase();
            int owner = gameState.getCurrentPlayer();
            forwardModel.next(gameState, action);
            if (action instanceof PlaceSettlementWithRoad p && gameState instanceof CatanGameState catan) {
                CatanTile tile = catan.getTile(p.hex);
                firstSetupVertices.putIfAbsent(p.player,
                        CatanSetupObservation.vertexIds(catan).get(tile.getVertexID(p.vertex)));
            }
            if (catanRecorder != null)
                catanRecorder.afterAction((CatanGameState) gameState, action, phase, owner, lastSeed);
        } else if (forwardModel instanceof ITreeActionSpace) {
            if (actionID < 0 || actionID >= leaves.size())
                throw new IndexOutOfBoundsException("Invalid action index: " + actionID);
            ActionTreeNode node = leaves.get(actionID);
            AbstractAction action = node.getAction();
            forwardModel.next(gameState, action);
        }
        else throw new Exception("Function is not implemented");
    }

    // --End of Wrapper Functions--

    public void reset(){
        closeCatanSetupSearch();
        firstSetupVertices.clear();
        // Reset game instance, run built-in agents until a python agent is required to make a decision
        this.lastSeed = seedRandom.nextLong();
        this.game.reset(players, lastSeed);
        this.catanRecorder = catanReportPath == null ? null :
                new CatanExperimentRecorder(catanReportPath, catanReportMetadata);
        this.tick = 0;
        this.game.setTurnPause(0);
        this.gameState = game.getGameState();
        this.forwardModel = game.getForwardModel();
        if (catanPreRollCheckpoint)
            ((CatanForwardModel) forwardModel).armBeforeFirstRoll((CatanGameState) gameState);
        for (int seat = 0; seat < 4; seat++) {
            if (setupMCTS[seat] != null) initialiseCatanMCTS(setupMCTS[seat], seat);
            if (playMCTS[seat] != null) initialiseCatanMCTS(playMCTS[seat], seat);
        }
        this.availableActions = forwardModel.computeAvailableActions(gameState);

        
        // execute the game if needed until Python agent is required to make a decision
        boolean isTerminal = nextDecision();
        

        // get action tree for current player
        if (forwardModel instanceof ITreeActionSpace && this.root == null){
            this.root = ((ITreeActionSpace)this.forwardModel).initActionTree(this.gameState);
        }
        // update with initial actions
        // Compute the updated available actions and the action tree
        AbstractGameState observation = gameState.copy(gameState.getCurrentPlayer());
        this.availableActions = forwardModel.computeAvailableActions(observation);
        if (forwardModel instanceof ITreeActionSpace) {
            this.root = ((ITreeActionSpace)this.forwardModel).updateActionTree(this.root, this.gameState);
            this.leaves = root.getLeafNodes();
        }
    }


   

    public int getPlayerID(){
        return gameState.getCurrentPlayer();
    }

    public boolean isDone(){
        return !gameState.isNotTerminal();
    }

    public double getReward(){
        return gameState.getGameScore(gameState.getCurrentPlayer());
    }

    public List<AbstractAction> getActions(){
        return availableActions;
    }

    // Executes game loop until RL agent is required to make a decision
    // returns true if game is over
    public boolean nextDecision(){
        int activePlayer = gameState.getCurrentPlayer();
        AbstractPlayer currentPlayer = players.get(activePlayer);
        while ( !(currentPlayer instanceof PythonAgent)){
            AbstractGameState observation = gameState.copy(activePlayer);
            List<core.actions.AbstractAction> observedActions = forwardModel.computeAvailableActions(observation);

            if (isDone()){
                // game is over
                return true;
            }

            // Start the timer for this decision
            gameState.playerTimer[activePlayer].resume();

            // Either ask player which action to use or, in case no actions are available, report the updated observation
            core.actions.AbstractAction action = null;
            if (observedActions.size() > 0) {
                if (observedActions.size() == 1 && (!(currentPlayer instanceof HumanGUIPlayer) || observedActions.get(0) instanceof DoNothing)) {
                    // Can only do 1 action, so do it.
                    action = observedActions.get(0);
                    currentPlayer.registerUpdatedObservation(observation);
                } else {
                    // Get action from player, and time it
                    action = currentPlayer.getAction(observation, observedActions);
                }
            } else {
                currentPlayer.registerUpdatedObservation(observation);
            }

            // End the timer for this decision
            gameState.playerTimer[activePlayer].pause();
            gameState.playerTimer[activePlayer].incrementAction();

            if (gameState.coreGameParameters.verbose && !(action == null)) {
                System.out.println(action);
            }
            if (action == null)
                throw new AssertionError("We have a NULL action in the Game loop");

            // Check player timeout
            forwardModel.next(gameState, action);
            tick++;

            activePlayer = gameState.getCurrentPlayer();
            currentPlayer = players.get(gameState.getCurrentPlayer());
        }
        return false;
    }


    public AbstractGameState step(int actionId) throws Exception{
        if (isCatanBeforeFirstRoll()) throw new IllegalStateException("Resume the first roll before stepping");
        // execute action and loop until an RL agent is required to make a decision
        if (isDone()){
            throw new Exception("Need to reset the environment after each finished episode");
        } else if (this.gameState == null){
            throw new Exception("Need to reset the environment before calling step");
        }
        // executes the seleted actions
        executeAction(actionId);
        if (isCatanBeforeFirstRoll()) {
            availableActions = List.of(); // No legal main-game choice exists until resume rolls the dice.
            return gameState.copy(gameState.getCurrentPlayer());
        }
        if (isDone()){
            availableActions = List.of();
            return gameState.copy(gameState.getCurrentPlayer());
        }

        // update game until RL agent is required to make a decision - if game is over in the mean time returns isTerminal
        boolean isTerminal = nextDecision();
        if (isTerminal){
            availableActions = List.of();
            return gameState.copy(gameState.getCurrentPlayer());
        }

        int activePlayer = gameState.getCurrentPlayer();
        AbstractGameState observation = gameState.copy(activePlayer);

        // Compute the updated available actions and the action tree
        this.availableActions = forwardModel.computeAvailableActions(observation);
        if (forwardModel instanceof ITreeActionSpace) {
            this.root = ((ITreeActionSpace)this.forwardModel).updateActionTree(this.root, this.gameState);
            this.leaves = root.getLeafNodes();
        }

        return observation;
    }

    public int getTick(){
        return this.tick;
    }

    /** Configure one output file per episode before reset. JSON metadata names the seat and control policies. */
    public void configureCatanExperiment(String outputPath, String metadataJson) throws Exception {
        if (!(game.getGameState() instanceof CatanGameState)) throw new IllegalStateException("Not Catan");
        catanReportPath = Path.of(outputPath);
        catanReportMetadata = new JSONParser().parse(metadataJson);
        if (!(catanReportMetadata instanceof Map)) throw new IllegalArgumentException("Metadata must be a JSON object");
    }

    /** Keep two independently seeded TAG search agents per seat, if both roles use TAG MCTS. */
    public void configureCatanMCTS(int seat, String role, String profilePath, long seed) {
        if (!(game.getGameState() instanceof CatanGameState) || seat < 0 || seat >= 4)
            throw new IllegalArgumentException("Expected a four-seat Catan game");
        AbstractPlayer player = PlayerFactory.createPlayer(profilePath);
        if (!(player instanceof MCTSPlayer mcts))
            throw new IllegalArgumentException("Profile is not a TAG MCTS player: " + profilePath);
        mcts.getParameters().setParameterValue("randomSeed", (int) seed);
        mcts.getParameters().setRandomSeed(seed);
        mcts.getParameters().setParameterValue("resetSeedEachGame", true);
        mcts.getParameters().resetSeedEachGame = true;
        if ("setup".equals(role)) setupMCTS[seat] = mcts;
        else if ("play".equals(role)) playMCTS[seat] = mcts;
        else throw new IllegalArgumentException("Expected setup or play role");
    }

    private void initialiseCatanMCTS(MCTSPlayer mcts, int seat) {
        mcts.setPlayerID(seat);
        mcts.setForwardModel(forwardModel);
        mcts.initializePlayer(gameState.copy(seat));
    }

    /** Select only an action that can be uniquely matched to the current live legal list. */
    public int chooseCatanMCTSAction(int seat, String role) {
        if (!(gameState instanceof CatanGameState state) || seat != state.getCurrentPlayer()
                || isCatanBeforeFirstRoll()) throw new IllegalStateException("Not an active Catan decision");
        boolean setup = state.getGamePhase() == CatanGameState.CatanGamePhase.Setup;
        if (setup != "setup".equals(role) || (!setup && !"play".equals(role)))
            throw new IllegalArgumentException("Wrong MCTS role for current phase");
        MCTSPlayer mcts = setup ? setupMCTS[seat] : playMCTS[seat];
        if (mcts == null) throw new IllegalStateException("MCTS role not configured for seat " + seat);
        AbstractGameState observation = gameState.copy(seat);
        List<AbstractAction> observed = forwardModel.computeAvailableActions(observation);
        if (observed.size() != availableActions.size()) throw new IllegalStateException("Live actions changed");
        for (int i = 0; i < observed.size(); i++)
            if (!sameAction(observed.get(i), availableActions.get(i)))
                throw new IllegalStateException("Live action order changed at " + i);
        mcts.registerUpdatedObservation(observation);
        AbstractAction selected = mcts.getAction(observation, observed);
        // Action text is a display label, not an identity: some Catan actions
        // print the same text despite having different internal choices.
        // Prefer the action's equality contract; if the legal list contains
        // equivalent duplicates, either index has the same effect.
        for (int i = 0; i < observed.size(); i++)
            if (selected.getClass() == observed.get(i).getClass() && selected.equals(observed.get(i)))
                return i;
        int textMatch = -1;
        for (int i = 0; i < observed.size(); i++) {
            if (selected.getClass() == observed.get(i).getClass()
                    && selected.toString().equals(observed.get(i).toString())) {
                if (textMatch != -1)
                    throw new IllegalStateException("TAG MCTS action has multiple text matches but no equal legal action: "
                            + selected.getClass().getSimpleName() + " (seat " + seat + ")");
                textMatch = i;
            }
        }
        if (textMatch < 0) throw new IllegalStateException("TAG MCTS returned an illegal action: " + selected);
        return textMatch;
    }

    private static boolean sameAction(AbstractAction a, AbstractAction b) {
        return a.getClass() == b.getClass() &&
                (a.equals(b) || a.toString().equals(b.toString()));
    }

    /** Opt-in pause *before* TAG's first setup-to-main dice roll. Configure before reset. */
    public void configureCatanPreRollCheckpoint() {
        if (!(game.getGameState() instanceof CatanGameState)) throw new IllegalStateException("Not Catan");
        catanPreRollCheckpoint = true;
    }

    public boolean isCatanBeforeFirstRoll() {
        return gameState instanceof CatanGameState state && forwardModel instanceof CatanForwardModel model
                && model.isBeforeFirstRoll(state);
    }

    public String getCatanSetupCheckpointJson() {
        if (!isCatanBeforeFirstRoll() || catanRecorder == null)
            throw new IllegalStateException("No pre-roll setup checkpoint");
        Map<String, Object> checkpoint = catanRecorder.setupCheckpoint(lastSeed);
        checkpoint.put("diceSeed", ((games.catan.CatanParameters) gameState.getGameParameters()).diceSeed);
        return org.json.simple.JSONValue.toJSONString(checkpoint);
    }

    /** Render the live TAG board during setup or at the pre-roll checkpoint. */
    public void saveCatanBoardPng(String filename) throws Exception {
        if (!(gameState instanceof CatanGameState state) ||
                (state.getGamePhase() != CatanGameState.CatanGamePhase.Setup && !isCatanBeforeFirstRoll()))
            throw new IllegalStateException("Board snapshot requires setup or the pre-roll checkpoint");
        CatanBoardView view = new CatanBoardView((CatanGameState) gameState);
        Dimension size = view.getPreferredSize();
        view.setSize(size);
        BufferedImage image = new BufferedImage(size.width, size.height, BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(java.awt.Color.WHITE);
            graphics.fillRect(0, 0, size.width, size.height);
            view.paint(graphics);
        } finally { graphics.dispose(); }
        Path path = Path.of(filename).toAbsolutePath();
        Files.createDirectories(path.getParent());
        try (java.io.OutputStream stream = Files.newOutputStream(path,
                java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE)) {
            if (!ImageIO.write(image, "png", stream)) throw new IllegalStateException("PNG writer unavailable");
        }
    }

    /** Continue the SAME game, rolling exactly once and returning to the next Python decision. */
    public void resumeCatanFirstRoll() {
        if (!isCatanBeforeFirstRoll()) throw new IllegalStateException("No pending first roll");
        ((CatanForwardModel) forwardModel).resumeFirstRoll((CatanGameState) gameState);
        availableActions = forwardModel.computeAvailableActions(gameState.copy(gameState.getCurrentPlayer()));
    }

    /** Start a disposable branch tree at the current setup decision. Root handle is 0. */
    public String startCatanSetupSearch() {
        closeCatanSetupSearch();
        if (!(gameState instanceof CatanGameState state)) throw new IllegalStateException("Not Catan");
        catanSetupSearch = new CatanSetupSearch(state, forwardModel, firstSetupVertices);
        String root = catanSetupSearch.observe(0);
        // The root's node-local indices must match the live legal list exactly.
        org.json.simple.JSONObject data;
        try {
            data = (org.json.simple.JSONObject) new JSONParser().parse(root);
        } catch (org.json.simple.parser.ParseException e) {
            closeCatanSetupSearch();
            throw new IllegalStateException(e);
        }
        String live = getCatanSetupActionsJson();
        try {
            org.json.simple.JSONArray choices = (org.json.simple.JSONArray) data.get("choices");
            org.json.simple.JSONArray liveChoices = (org.json.simple.JSONArray) new JSONParser().parse(live);
            if (choices.size() != liveChoices.size()) throw new IllegalStateException("Root actions differ from live actions");
            for (int i = 0; i < choices.size(); i++) {
                Map<?, ?> a = (Map<?, ?>) choices.get(i), b = (Map<?, ?>) liveChoices.get(i);
                if (!a.get("settlementVertexId").equals(b.get("settlementVertexId")) ||
                        !a.get("roadEdgeId").equals(b.get("roadEdgeId")))
                    throw new IllegalStateException("Root action index differs from live index " + i);
            }
        } catch (RuntimeException | org.json.simple.parser.ParseException e) {
            closeCatanSetupSearch();
            throw new IllegalStateException("Invalid setup search root", e);
        }
        return root;
    }

    public String getCatanSetupSearchNodeJson(int handle) {
        if (catanSetupSearch == null) throw new IllegalStateException("No active setup search");
        return catanSetupSearch.observe(handle);
    }

    public int branchCatanSetupSearch(int handle, int index) {
        if (catanSetupSearch == null) throw new IllegalStateException("No active setup search");
        return catanSetupSearch.branch(handle, index);
    }

    public void releaseCatanSetupSearchNode(int handle) {
        if (catanSetupSearch == null) throw new IllegalStateException("No active setup search");
        catanSetupSearch.release(handle);
    }

    /** Attach search diagnostics to the recorder's metadata, not to policy observations. */
    @SuppressWarnings("unchecked")
    public void recordCatanSetupSearchDiagnostics(String diagnosticsJson) throws Exception {
        if (catanRecorder == null || !(catanReportMetadata instanceof Map<?, ?>))
            throw new IllegalStateException("No active Catan experiment");
        Object parsed = new JSONParser().parse(diagnosticsJson);
        if (!(parsed instanceof Map<?, ?> data) || !(data.get("seat") instanceof Number seat)
                || seat.intValue() < 0 || seat.intValue() >= 4)
            throw new IllegalArgumentException("Expected seat-indexed search diagnostics");
        Map<String, Object> metadata = (Map<String, Object>) catanReportMetadata;
        Map<String, Object> diagnostics = (Map<String, Object>) metadata.computeIfAbsent(
                "setupSearchDiagnostics", key -> new LinkedHashMap<String, Object>());
        String key = Integer.toString(seat.intValue());
        Object previous = diagnostics.get(key);
        if (previous == null) diagnostics.put(key, parsed);
        else if (previous instanceof List<?> list) {
            ((List<Object>) list).add(parsed);
        } else {
            List<Object> history = new ArrayList<>();
            history.add(previous);
            history.add(parsed);
            diagnostics.put(key, history);
        }
    }

    public void closeCatanSetupSearch() {
        if (catanSetupSearch != null) catanSetupSearch.close();
        catanSetupSearch = null;
    }

    /** Current flat setup choices, aligned exactly with getActionMask indices. */
    public String getCatanSetupActionsJson() {
        if (!(gameState instanceof CatanGameState state)) throw new IllegalStateException("Not Catan");
        java.util.List<Map<String, Object>> choices = new java.util.ArrayList<>();
        Map<Integer, Integer> vertices = CatanSetupObservation.vertexIds(state);
        Map<Integer, Integer> edges = CatanSetupObservation.edgeIds(state);
        for (int i = 0; i < availableActions.size(); i++) {
            AbstractAction action = availableActions.get(i);
            if (!(action instanceof PlaceSettlementWithRoad p)) continue;
            CatanTile tile = state.getTile(p.hex);
            Map<String, Object> choice = new LinkedHashMap<>();
            choice.put("index", i);
            choice.put("type", "PlaceSettlementWithRoad");
            choice.put("playerId", p.player);
            choice.put("settlementVertexId", vertices.get(tile.getVertexID(p.vertex)));
            choice.put("roadEdgeId", edges.get(tile.getEdgeID(p.edge)));
            choices.add(choice);
        }
        return org.json.simple.JSONValue.toJSONString(choices);
    }

    public long getSeed(){
        return this.lastSeed;
    }

    public CoreConstants.GameResult[] getPlayerResults(){
        return this.gameState.getPlayerResults();
    }

    public int sampleRNDAction(int[] mask, Random rnd){
        /* take the action mask and sample a valid random action */
        int[] trueIdx = IntStream.range(0, mask.length)
                .filter(i -> mask[i] == 1)
                .toArray();
        int rndIdx = trueIdx[rnd.nextInt(trueIdx.length)];
        return rndIdx;
    }

    public static void main(String[] args) {
        long seed = 2466;
        Random rnd = new Random(seed);
        ArrayList<AbstractPlayer> players = new ArrayList<>();
        String availableGames = PyTAG.getSupportedGamesJSON();

        // set up players
//        players.add(new MCTSPlayer());
        players.add(new PythonAgent());
        players.add(new RandomPlayer(rnd));
//        players.add(new PythonAgent());

        boolean usePyTAG = true;

        int wins = 0;
        int episodes = 0;

        boolean done = false;
        int MAX_EPISODES = 100;
        int steps = 0;
        String obsType = "json";

        try {
            // Initialise the game
            PyTAG env = new PyTAG(GameType.valueOf("TicTacToe"), null, players, 343, true);
            if (!usePyTAG) env.game.getCoreParameters().actionSpace = new ActionSpace(ActionSpace.Structure.Default);

            // reset is always required before starting a new episode
            env.reset();
            while (!done){

                if (usePyTAG){

                    // get action mask and sample random action
                    int randomAction = env.sampleRNDAction(env.getActionMask(), rnd);

                    // get observation vector
                    if (obsType.equals("vector")){
                        double[] obs = env.getObservationVector();
                    } else if (obsType.equals("json")){
                        String json = env.getObservationJson();
                    }
//                    double[] obs = env.getObservationVector();
//                    String json = env.getObservationJson();
                    double reward = env.getReward();
//                    System.out.println("at step " + steps + " the reward is " + reward + "player ID " + env.gameState.getCurrentPlayer());

                    // step the environment
                    env.step(randomAction);
                } else {
                    // this is the normal game loop
                    List<AbstractAction> actions = env.forwardModel.computeAvailableActions(env.gameState);

                    double reward = env.getReward();
//                    System.out.println("at step " + steps + " the reward is " + reward + "player ID " + env.gameState.getCurrentPlayer());

                    int randomAction = rnd.nextInt(actions.size());
                    env.step(randomAction);
//                    env.forwardModel.next(env.gameState, actions.get(randomAction));

                }

                // update stats
                steps += 1;
                done = env.isDone();
                if (done){
                    episodes += 1;
                    System.out.println("episodes " + episodes + " is done in " + steps + " ; outcome:  " + env.getPlayerResults()[0].value);
                    if (env.getPlayerResults()[0] == CoreConstants.GameResult.WIN_GAME)wins += 1;
                    if (episodes == MAX_EPISODES)break;
                    env.reset();
                    done = false;
                    steps = 0;
                }
            }
        } catch (Exception e){
            System.out.println("Exception during game initialisation" + e);
        }
        System.out.println("Run finished won " + wins + " out of " + episodes);


    }  
 
}
