/*
	Copyright 2006-2023 by Dave Dyer

    This file is part of the Boardspace project.
    
    Boardspace is free software: you can redistribute it and/or modify it under the terms of 
    the GNU General Public License as published by the Free Software Foundation, 
    either version 3 of the License, or (at your option) any later version.
    
    Boardspace is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
    without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. 
    See the GNU General Public License for more details.

    You should have received a copy of the GNU General Public License along with Boardspace.
    If not, see https://www.gnu.org/licenses/. 
 */
package chess;
/**
 * TODO: needs to be more willing to accept draws in cases where the material is known to be inadequate
 * TODO: ultima needs to be better at checkmate
 */
import online.game.*;

import static chess.ChessMovespec.*;

import java.util.*;

import lib.*;
import lib.Random;
/**
 * ChessBoard knows all about the game of Chess.
 * It gets a lot of logistic support from game.rectBoard, 
 * which knows about the coordinate system.  
 * 
 * This class doesn't do any graphics or know about anything graphical, 
 * but it does know about states of the game that should be reflected 
 * in the graphics.
 * 
 *  The principle interface with the game viewer is the "Execute" method
 *  which processes moves.  Note that this
 *  
 *  In general, the state of the game is represented by the contents of the board,
 *  whose turn it is, and an explicit state variable.  All the transitions specified
 *  by moves are mediated by the state.  In general, my philosophy is to be extremely
 *  restrictive about what to allow in each state, and have a lot of trip wires to
 *  catch unexpected transitions.   We expect to be fed only legal moves, but mistakes
 *  will be made and it's good to have the maximum opportunity to catch the unexpected.
 *  
 * Note that none of this class shows through to the game controller.  It's purely
 * a private entity used by the viewer and the robot.
 * 
 * @author ddyer
 *
 */

class ChessBoard extends rectBoard<ChessCell> implements BoardProtocol,ChessConstants
{	static int REVISION = 102;			// revision numbers start at 100
										// revision 102 adds defense against multiple draw offers
	static final int White_Chip_Index = 0;
	static final int Black_Chip_Index = 1;
	static final ChessId RackLocation[] = { ChessId.White_Chip_Pool,ChessId.Black_Chip_Pool};
	static final ChessId CaptureLocation[] = { ChessId.White_Captured, ChessId.Black_Captured};
    static final String[] GRIDSTYLE = { "1", null, "A" }; // left and bottom numbers
    
    static final char OOO_KING = 'C';	// castling destinations
    static final char OOO_ROOK = 'D';
    static final char OO_KING = 'G';
    static final char OO_ROOK = 'F';
    static final char HORDE_EXTRA_PAWNS[] = { 'B','C','F','G' };	// the fifth rank pawns in horde chess

	public int getMaxRevisionLevel() { return(REVISION); }
	
	static int ForwardDirection[] = { CELL_UP, CELL_DOWN};
	private int forwardDirection(int who) { return(ForwardDirection[getColorMap()[who]]); }
	
	static int Starting_Row[] = {1,8};
	private int startingRow(int who) { return(Starting_Row[getColorMap()[who]]); }
	
	static int Pawn_Starting_Row[] = { 2,7 };
	private int pawnStartingRow(int who) { return(Pawn_Starting_Row[getColorMap()[who]]); }
	
	static int rookDirections[] = { CELL_UP, CELL_LEFT, CELL_RIGHT, CELL_DOWN };
	static int bishopDirections[] = { CELL_UP_LEFT, CELL_UP_RIGHT, CELL_DOWN_LEFT, CELL_DOWN_RIGHT };
	static int queenDirections[] = { CELL_UP, CELL_LEFT,CELL_RIGHT,CELL_DOWN, 
					CELL_UP_LEFT,CELL_UP_RIGHT,CELL_DOWN_LEFT,CELL_DOWN_RIGHT};
    public int boardColumns;	// size of the board
    public int boardRows;
    public void SetDrawState() { setState(ChessState.Draw); }
    public ChessChip selectedForPromotion = null;
    public ChessChip rack[] = null;	// the pool of chips for each player.  
    public static char standardKingRookCol = 'H';
    public static char standardQueenRookCol = 'A';
	public char kingRookCol = standardKingRookCol;
	public char queenRookCol = standardQueenRookCol;
    public CellStack animationStack = new CellStack();
    //
    // private variables
    //
    private RepeatedPositions repeatedPositions = null;		// shared with the viewer
    private ChessState board_state = ChessState.Play;	// the current board state
    private ChessState unresign = null;					// remembers the previous state when "resign"
    Variation variation = Variation.Chess;
    public ChessState getState() { return(board_state); } 
	public void setState(ChessState st) 
	{ 	unresign = (st==ChessState.Resign)?board_state:null;
		board_state = st;
		if(!board_state.GameOver()) 
			{ AR.setValue(win,false); 	// make sure "win" is cleared
			}
	}
    private ChessId playerColor[]={ChessId.White_Chip_Pool,ChessId.Black_Chip_Pool};
 	public ChessId getPlayerColor(int p) { return(playerColor[p]); }
    
    // intermediate states in the process of an unconfirmed move should
    // be represented explicitly, so unwinding is easy and reliable.
    public ChessChip pickedObject = null;
    public int pickedIndex = -1;
    private CellStack pickedSourceStack = new CellStack();
    private CellStack droppedDestStack = new CellStack();
    private StateStack dropState = new StateStack();
    private CellStack captureStack = new CellStack();
    private IStack capeeStack = new IStack();
    public ChessCell lastDest[] = {null,null};				// last spot the opponent dropped, for the UI and en passe captures
    public ChessCell lastSrc[] = {null,null};				// last source for UI and en passe captures
    
    public ChessCell kingLocation[] = {null,null};
    public ChessCell captured[] = new ChessCell[2];
    public ChessCell visibleCaptured(int player) 
	{ switch(variation)
		{
		default: return captured[player];
		case CrazyHouse: 
			// for crazy house, we display the capture pieces on "our" side
			// where we can grab and re-deploy them
			return captured[player^1]; 
		}
	}

    int lastProgressMove = 0;		// last move where a pawn was advanced
    int lastDrawMove = 0;			// last move where a draw was offered
    int robotDepth = 0;		// current depth of robot search.  This is used to make faster wins look better
    						// than slower wins.  It's part of the board so multiple threads have independent values.
  	private StateStack robotState = new StateStack();
  	private CellStack robotLast = new CellStack();
  	private IStack robotCapture = new IStack();
  	public boolean robotBoard = false;
  	
    CellStack occupiedCells[] = new CellStack[] { new CellStack(),new CellStack() };	// cells occupied, per color
    CellStack emptyCells = new CellStack();
    
    private boolean kingHasMoved[] = new boolean[2];
    private boolean kingRookHasMoved[] = new boolean[2];
    private boolean queenRookHasMoved[] = new boolean[2];
    private ChessMovespec castleMove = null;
    public int lastPlacedIndex = -1;
	int previousLastPlaced = -1;
  	int previousLastEmptied = -1;
  	ChessChip previousLastContents = null;
  	
	// factory method
	public ChessCell newcell(char c,int r)
	{	return(new ChessCell(c,r));
	}
    public ChessBoard(String init,long rv,int np,RepeatedPositions rep,int map[],int rev) // default constructor
    {   repeatedPositions = rep;
    	displayParameters.reverse_y = true;			// put white on top
        setColorMap(map, np);
        doInit(init,rv,np,rev); // do the initialization 
        autoReverseYNormal();		// reverse_y based on the color map
     }


	public void sameboard(BoardProtocol f) { sameboard((ChessBoard)f); }

    /**
     * Robots use this to verify a copy of a board.  If the copy method is
     * implemented correctly, there should never be a problem.  This is mainly
     * a bug trap to see if clone,digest and sameboard methods agree.
     * @param from_b
     */
    public void sameboard(ChessBoard from_b)
    {
    	super.sameboard(from_b);	// calls sameCell for each cell, also for inherited class variables.
    	G.Assert(unresign==from_b.unresign,"unresign mismatch");
       	G.Assert(AR.sameArrayContents(win,from_b.win),"win array contents match");
       	G.Assert(sameCells(kingLocation, from_b.kingLocation),"kinglocation mismatch");
       	G.Assert(AR.sameArrayContents(playerColor,from_b.playerColor),"playerColor contents match");
       	G.Assert(sameCells(pickedSourceStack,from_b.pickedSourceStack),"pickedSourceStack mismatch");
       	G.Assert(sameCells(captured, from_b.captured), "captured mismatch");
        G.Assert(sameCells(droppedDestStack,from_b.droppedDestStack),"droppedDestStack mismatch");
        G.Assert(dropState.eqContents(from_b.dropState),"dropState mismatch");
        G.Assert(pickedObject==from_b.pickedObject,"pickedObject doesn't match");
        G.Assert(occupiedCells[FIRST_PLAYER_INDEX].size()==from_b.occupiedCells[FIRST_PLAYER_INDEX].size(),"occupiedCells mismatch");
        G.Assert(occupiedCells[SECOND_PLAYER_INDEX].size()==from_b.occupiedCells[SECOND_PLAYER_INDEX].size(),"occupiedCells mismatch");
        G.Assert(emptyCells.size()==from_b.emptyCells.size(),"emptyCells mismatch");
        G.Assert(AR.sameArrayContents(kingHasMoved,from_b.kingHasMoved),"king moved mismatch");
        G.Assert(AR.sameArrayContents(kingRookHasMoved,from_b.kingRookHasMoved),"king rook moved mismatch");
        G.Assert(AR.sameArrayContents(queenRookHasMoved,from_b.queenRookHasMoved),"queen rook moved mismatch");
        G.Assert(selectedForPromotion==from_b.selectedForPromotion,"selectedForPromotion Mismatch");
        // this is a good overall check that all the copy/check/digest methods
        // are in sync, although if this does fail you'll no doubt be at a loss
        // to explain why.
        checkDigestSame(from_b);

    }
    
    @SuppressWarnings("unused")
	private void checkOccupied()
    {	/* for(int j=0;j<2;j++)
    	{
    	CellStack cs = occupiedCells[j];
    	ChessId targetColor = playerColor[j];
    	for(int i=0;i<cs.size();i++)
    		{
    			ChessCell c = cs.elementAt(i);
    			ChessChip top = c.topChip();
    			G.Assert((top!=null) && (top.color==targetColor),"incorrectly occupied %s %s",c,top);
    		}
    	}
    	for(int lim=emptyCells.size()-1; lim>=0; lim--)
    	{
    		ChessCell c = emptyCells.elementAt(lim);
    		G.Assert(c.topChip()==null,"%s should be empty",c);
    	}
    	*/
    }

    /** 
     * Digest produces a 64 bit hash of the game state.  This is used in many different
     * ways to identify "same" board states.  Some are germane to the ordinary operation
     * of the game, others are for system record keeping use; so it is important that the
     * game Digest be consistent both within a game and between games over a long period
     * of time which have the same moves. 
     * (1) Digest is used by the default implementation of EditHistory to remove moves
     * that have returned the game to a previous state; ie when you undo a move or
     * hit the reset button.  
     * (2) Digest is used after EditHistory to verify that replaying the history results
     * in the same game as the user is looking at.  This catches errors in implementing
     * undo, reset, and EditHistory
	 * (3) Digest is used by standard robot search to verify that move/unmove 
	 * returns to the same board state, also that move/move/unmove/unmove etc.
	 * (4) Digests are also used as the game is played to look for draw by repetition.  The state
     * after most moves is recorded in a hashtable, and duplicates/triplicates are noted.
     * (5) games where repetition is forbidden (like xiangqi/arimaa) can also use this
     * information to detect forbidden loops.
	 * (6) Digest is used in fraud detection to see if the same game is being played
     * over and over. Each game in the database contains a digest of the final
     * state of the game, and a midpoint state of the game. Other site machinery
     * looks for duplicate digests.  
     * (7) digests are also used in live play to detect "parroting" by running two games
     * simultaneously and playing one against the other.
     */
   public long Digest()
    {

        // the basic digestion technique is to xor a bunch of random numbers. The key
        // trick is to always generate exactly the same sequence of random numbers, and
        // xor some subset of them.  Note that if you tweak this, all the existing
        // digests are invalidated.
        //
        Random r = new Random(64 * 1000); // init the random number generator
        long v = super.Digest(r);

		v ^= chip.Digest(r,pickedObject);
		v ^= Digest(r,pickedIndex);
		v ^= Digest(r,pickedSourceStack);
		v ^= Digest(r,droppedDestStack);
		v ^= Digest(r,captureStack);
		v ^= Digest(r,capeeStack);
		v ^= Digest(r,captured);
		v ^= Digest(r,kingLocation);
		v ^= Digest(r,kingHasMoved);
		v ^= Digest(r,kingRookHasMoved);
		v ^= Digest(r,queenRookHasMoved);
		v ^= Digest(r,occupiedCells[SECOND_PLAYER_INDEX].size());	// not completely specific because the stack can be shuffled
		v ^= Digest(r,occupiedCells[FIRST_PLAYER_INDEX].size());
		v ^= Digest(r,emptyCells.size());
		v ^= Digest(r,board_state);
		v ^= Digest(r,whoseTurn);
		v ^= Digest(r,selectedForPromotion);
        return (v);
    }
   public ChessBoard cloneBoard() 
	{ ChessBoard copy = new ChessBoard(gametype,randomKey,players_in_game,repeatedPositions,getColorMap(),revision);
	  copy.copyFrom(this); 
	  return(copy);
	}
   public void copyFrom(BoardProtocol b) { copyFrom((ChessBoard)b); }


    /* make a copy of a board.  This is used by the robot to get a copy
     * of the board for it to manupulate and analyze without affecting 
     * the board that is being displayed.
     *  */
    public void copyFrom(ChessBoard from_b)
    {	
        super.copyFrom(from_b);			// copies the standard game cells in allCells list
        pickedObject = from_b.pickedObject;	
        pickedIndex = from_b.pickedIndex;
        getCell(pickedSourceStack,from_b.pickedSourceStack);
        getCell(droppedDestStack,from_b.droppedDestStack);
        getCell(kingLocation,from_b.kingLocation);
        copyFrom(captured,from_b.captured);
        dropState.copyFrom(from_b.dropState);
        getCell(captureStack,from_b.captureStack);
        capeeStack.copyFrom(from_b.capeeStack);
        getCell(occupiedCells,from_b.occupiedCells);
        getCell(emptyCells,from_b.emptyCells);
        AR.copy(kingHasMoved,from_b.kingHasMoved);
        AR.copy(kingRookHasMoved,from_b.kingRookHasMoved);
        AR.copy(queenRookHasMoved,from_b.queenRookHasMoved);
        
        AR.copy(playerColor,from_b.playerColor);
        board_state = from_b.board_state;
        lastProgressMove = from_b.lastProgressMove;
        lastDrawMove = from_b.lastDrawMove;
        selectedForPromotion = from_b.selectedForPromotion;
        castleMove = from_b.castleMove;
        getCell(lastDest,from_b.lastDest);
        getCell(lastSrc,from_b.lastSrc);
        unresign = from_b.unresign;
        repeatedPositions = from_b.repeatedPositions;
        robotBoard = from_b.robotBoard;
        previousLastPlaced = from_b.previousLastPlaced;
        previousLastEmptied = from_b.previousLastEmptied;
        previousLastContents = from_b.previousLastContents;
        lastPlacedIndex = from_b.lastPlacedIndex;
        robotCapture.copyFrom(from_b.robotCapture);
        getCell(robotLast,from_b.robotLast);
        
        if(robot==null && G.debug()) { sameboard(from_b); }
    }
    public void doInit(String gtype,long rv)
    {
    	doInit(gtype,rv,players_in_game,revision);
    }
    private int playerIndex(ChessChip top)
    {
    	return((playerColor[FIRST_PLAYER_INDEX]==top.color) ? FIRST_PLAYER_INDEX : SECOND_PLAYER_INDEX);
    }
    private void addChip(ChessCell c,ChessChip top)
    {	//G.Assert(c.onBoard,"must be on the board");
    	//G.Assert(c.topChip()==null,"must be empty");
    	c.addChip(top);
    	int ci = playerIndex(top);
    	if(top.isKing())
    	{	kingLocation[ci] = c;
    	}
    	//G.Assert(top.color==playerColor[ci],"matching color");
     	emptyCells.QRRemove(c);
       	occupiedCells[ci].push(c);
   }
    //
    // horde chess: white has 36 pawns and no king, black has the normal army.
    // black wins by capturing every white piece, white wins by checkmate.
    //
    private boolean hordeSide(int who)
    {	return((variation==Variation.Horde) && (playerColor[who]==ChessId.White_Chip_Pool));
    }
    // the player index that owns the horde
    private int hordePlayer()
    {	return((playerColor[FIRST_PLAYER_INDEX]==ChessId.White_Chip_Pool) ? FIRST_PLAYER_INDEX : SECOND_PLAYER_INDEX);
    }
    // true if this player's king is gone.  The horde never had one.
    private boolean kingMissing(int who)
    {	return((kingLocation[who]==null) && !hordeSide(who));
    }
    public ChessChip[] getBackRowInit(int pl)
    {
    	switch(variation)
    	{
    	default:
    	case Chess:
    	case Atomic:
    	case CrazyHouse:
    	case Chess960:
    	case Horde:
    		return pl==0 ? ChessChip.whiteInit : ChessChip.blackInit;

    	case Ultima:
    		return pl!=0 
    			? revision>100 
    					? ChessChip.blackUltimaInit1 
    					: ChessChip.blackUltimaInit0
    			: ChessChip.whiteUltimaInit;
    	}
    }
    public ChessChip[] getBackRowInit()
    {
    	return getBackRowInit(getColorMap()[whoseTurn]);
    }
    /* initialize a board back to initial empty state */
    public void doInit(String gtype,long rv,int np,int rev)
    {  	drawing_style = DrawingStyle.STYLE_NOTHING; // STYLE_CELL or STYLE_LINES
		adjustRevision(rev);
    	Grid_Style = GRIDSTYLE; //coordinates left and bottom
    	randomKey = rv;
    	players_in_game = np;
		rack = new ChessChip[2];
    	Random r = new Random(67246765);
     	for(int i=0,pl=FIRST_PLAYER_INDEX;i<2; i++,pl=nextPlayer[pl])
    	{
     	kingLocation[i] = null;
     	occupiedCells[0].clear();
     	occupiedCells[1].clear();
     	AR.setValue(kingHasMoved, false);
     	AR.setValue(queenRookHasMoved, false);
     	AR.setValue(kingRookHasMoved, false);
     	captured[i] = new ChessCell(CaptureLocation[i],i);
     	}    
    	int colorMap[] = getColorMap();
    	int second = colorMap[SECOND_PLAYER_INDEX];
    	int first = colorMap[FIRST_PLAYER_INDEX];
     	variation = Variation.findVariation(gtype);
     	switch(variation)
     	{
     	default:  throw G.Error(WrongInitError,gtype);
     	case Chess:
     	case Atomic:
     	case Chess960:
     	case CrazyHouse:
     	case Horde:
    	case Ultima:
     		boardColumns = variation.size;
     		boardRows = variation.size;
     		initBoard(boardColumns,boardRows);
      		gametype = gtype;
     		break;
      	}

        allCells.setDigestChain(r);
	    setState(ChessState.Puzzle);
 		playerColor[first]=ChessId.White_Chip_Pool;
		playerColor[second]=ChessId.Black_Chip_Pool;

	    // fill the board with the background tiles
	    for(ChessCell c = allCells; c!=null; c=c.next)
	    {  int i = (c.row+c.col)%2;
	       c.addChip(ChessChip.getTile(i^1));
	    }
	    {
     	emptyCells.setSize(fullBoardSize);
     	int i=0;
     	for(ChessCell c = allCells; c!=null; c=c.next) 
     		{ if(c.topChip()==null) 
     			{  emptyCells.QRSet(c,i++); 
     			}
     		}}

	    switch(variation)
	    {
	    case Atomic:
	    case CrazyHouse:
	    case Ultima:
	    case Chess:
	    	{	
	    	ChessChip blackPawn = ChessChip.blackPawn;
	    	ChessChip whitePawn = ChessChip.whitePawn;
     		queenRookCol = standardQueenRookCol;
     		kingRookCol = standardKingRookCol;
	    	
	    	if(variation==Variation.Ultima)
	    	{
	    		blackPawn = ChessChip.blackCustodialPawn;
	    		whitePawn = ChessChip.whiteCustodialPawn;
	    		rack[first] = ChessChip.whiteImmobilizer;
		    	rack[second] = ChessChip.blackImmobilizer;
	    	}
	    	else
	    	{
		    	rack[first] = ChessChip.whitePawn;
		    	rack[second] = ChessChip.blackPawn;    		
	    	}
	    	{
	    	int col = 0;
	    	for(ChessChip ch : getBackRowInit(SECOND_PLAYER_INDEX))
	    	{
	    		addChip(getCell((char)('A'+col),Starting_Row[SECOND_PLAYER_INDEX]),ch);
	    		addChip(getCell((char)('A'+col),Pawn_Starting_Row[SECOND_PLAYER_INDEX]),blackPawn);
	    		col++;
	    	}}
	    	{
	    	int col = 0;
	    	for(ChessChip ch : getBackRowInit(FIRST_PLAYER_INDEX))
	    	{	addChip(getCell((char)('A'+col),Starting_Row[FIRST_PLAYER_INDEX]),ch);
	    	    addChip(getCell((char)('A'+col),Pawn_Starting_Row[FIRST_PLAYER_INDEX]),whitePawn);
	    	    col++;
	    	}}
	    	}
	    	break;

	    case Chess960:
	    {	IStack all = new IStack();
	    	Random random = new Random(rv);
	    	for(int i=0;i<ncols; i++) { all.push(i); }
	    	int kingCol = 1+random.nextInt(ncols-2);
	    	// rooks on opposite sides of the king
	    	int lrookCol = random.nextInt(kingCol);
	    	int rrookCol = 1+kingCol+random.nextInt(ncols-kingCol-1);
	    	all.removeValue(kingCol,true);
	    	all.removeValue(lrookCol,true);
	    	all.removeValue(rrookCol,true);
	    	// bishops on opposite colors
	    	int lbishopCol = all.elementAt(random.nextInt(all.size()));
	    	all.removeValue(lbishopCol,true);
	    	int rbishopCol = lbishopCol;
	    	while(((rbishopCol^lbishopCol)&1)==0) { rbishopCol = all.elementAt(random.nextInt(all.size())); }    	
	    	all.removeValue(rbishopCol,true);
	    	int queenCol = all.elementAt(random.nextInt(all.size()));
	    	all.removeValue(queenCol,true);
	    	int lknightCol = all.pop();
	    	int rknightCol = all.pop();
	    	
	    	addChip(getCell((char)('A'+kingCol),Starting_Row[FIRST_PLAYER_INDEX]),ChessChip.whiteKing);
	    	addChip(getCell((char)('A'+kingCol),Starting_Row[SECOND_PLAYER_INDEX]),ChessChip.blackKing);
	    	addChip(getCell((char)('A'+queenCol),Starting_Row[FIRST_PLAYER_INDEX]),ChessChip.whiteQueen);
	    	addChip(getCell((char)('A'+queenCol),Starting_Row[SECOND_PLAYER_INDEX]),ChessChip.blackQueen);
	    	
	    	addChip(getCell((char)('A'+lbishopCol),Starting_Row[FIRST_PLAYER_INDEX]),ChessChip.whiteBishop);
	    	addChip(getCell((char)('A'+lbishopCol),Starting_Row[SECOND_PLAYER_INDEX]),ChessChip.blackBishop);
	    	addChip(getCell((char)('A'+rbishopCol),Starting_Row[FIRST_PLAYER_INDEX]),ChessChip.whiteBishop);
	    	addChip(getCell((char)('A'+rbishopCol),Starting_Row[SECOND_PLAYER_INDEX]),ChessChip.blackBishop);
	    	
	    	addChip(getCell((char)('A'+lknightCol),Starting_Row[FIRST_PLAYER_INDEX]),ChessChip.whiteKnight);
	    	addChip(getCell((char)('A'+lknightCol),Starting_Row[SECOND_PLAYER_INDEX]),ChessChip.blackKnight);
	    	addChip(getCell((char)('A'+rknightCol),Starting_Row[FIRST_PLAYER_INDEX]),ChessChip.whiteKnight);
	    	addChip(getCell((char)('A'+rknightCol),Starting_Row[SECOND_PLAYER_INDEX]),ChessChip.blackKnight);
	    	
	    	addChip(getCell((char)('A'+lrookCol),Starting_Row[FIRST_PLAYER_INDEX]),ChessChip.whiteRook);
	    	addChip(getCell((char)('A'+lrookCol),Starting_Row[SECOND_PLAYER_INDEX]),ChessChip.blackRook);
	    	kingRookCol = (char)('A'+lrookCol);
	    	
	    	addChip(getCell((char)('A'+rrookCol),Starting_Row[FIRST_PLAYER_INDEX]),ChessChip.whiteRook);
	    	addChip(getCell((char)('A'+rrookCol),Starting_Row[SECOND_PLAYER_INDEX]),ChessChip.blackRook);
	    	queenRookCol = (char)('A'+rrookCol);
	    	for(int col = 0; col<ncols;col++)
	    	{		    	
	    		addChip(getCell((char)('A'+col),Pawn_Starting_Row[SECOND_PLAYER_INDEX]),ChessChip.blackPawn);
	    		addChip(getCell((char)('A'+col),Pawn_Starting_Row[FIRST_PLAYER_INDEX]),ChessChip.whitePawn);
	    	}
	    	rack[first] = ChessChip.whitePawn;
	    	rack[second] = ChessChip.blackPawn;
	    	}
	    	break;
	    	
	    case Horde:
	    	{	// white is the horde: ranks 1 to 4 full of pawns, plus pawns on b5 c5 f5 g5, and no king.
	    		// black has the normal army.
	    	rack[first] = ChessChip.whitePawn;
	    	rack[second] = ChessChip.blackPawn;
     		queenRookCol = standardQueenRookCol;
     		kingRookCol = standardKingRookCol;
	    	{
	    	int col = 0;
	    	for(ChessChip ch : getBackRowInit(SECOND_PLAYER_INDEX))
	    	{
	    		addChip(getCell((char)('A'+col),Starting_Row[SECOND_PLAYER_INDEX]),ch);
	    		addChip(getCell((char)('A'+col),Pawn_Starting_Row[SECOND_PLAYER_INDEX]),ChessChip.blackPawn);
	    		col++;
	    	}}
	    	for(int row=1; row<=4; row++)
	    	{	for(int col=0; col<ncols; col++)
	    		{	addChip(getCell((char)('A'+col),row),ChessChip.whitePawn);
	    		}
	    	}
	    	for(char col : HORDE_EXTRA_PAWNS)
	    	{	addChip(getCell(col,5),ChessChip.whitePawn);
	    	}
	    	}
	    	break;

	    default: break;

	    }

	    lastProgressMove = 0;
	    pickedIndex = -1;
	    lastDrawMove = 0;
	    castleMove = null;
	    robotDepth = 0;
	    selectedForPromotion = null;
	    robotState.clear();
	    robotLast.clear();
	    robotCapture.clear();
	    whoseTurn = FIRST_PLAYER_INDEX;
		acceptPlacement();
        AR.setValue(win,false);
        moveNumber = 1;
        previousLastEmptied = previousLastPlaced = -1;
        lastPlacedIndex = 1;
        
        // note that firstPlayer is NOT initialized here
    }
    
    private double pawnStructure(ChessCell c,int player)
    {	double val = 0;
    	int forward = forwardDirection(player);
    	for(int dir=0;dir<CELL_FULL_TURN;dir++)
    	{	
    		ChessCell adj = c.fastExitTo(dir);
    		if(adj!=null)
    		{
    		if((adj.row-c.row)==forward)
    		{	ChessChip atop = adj.topChip();
    			if((atop!=null)&&(playerIndex(atop)==player))
    			{if(adj.col==c.col)
    			{
    			// stacked pawns
    			val -= ChessPiece.Pawn.value;
    			}
    			else
    			{
    			// protecting pawns	
    			val += ChessPiece.Pawn.value;
    			}}
    		}
    		}

    	}   	
    	return(val/100.0);
    }
    public double scoreStartingValue(int who)
    {	double v = 0;
    	CellStack s = occupiedCells[who];
    	for(int lim=s.size()-1; lim>=0; lim--)
    	{	ChessCell cell = s.elementAt(lim);
    		ChessChip top = cell.topChip();
    		ChessPiece piece = top.piece;
    		v += piece.value;
    		switch(piece)
    		{
    		default: break;
    		case Pawn:
    			v += pawnStructure(cell,who);
    			break;
    		case Immobilizer:
    			v += scoreImmobilizer(cell,who,false);
    			break;
    		case Chamelion:
    			v += scoreImmobilizer(cell,who,true);
    			break;
    		}
    	}
    	return(v);
    }
    //
    // intended for endgame, add a bonus for the
    // squares currently acessible to the king.
    // this is used to incentivize squeezing the king
    // into ever smaller areas, as in king vs rook endings
    //
    private double scoreSmotherKing(int who)
    {	double val = 0;
    	if(hordeSide(who)) { return(0); }	// the horde has no king
    	int ncap = captured[who].height();
    	if(ncap>ncols)
    	{	// more than half captured
    	double range = sweepKingRange(who);
    	double quant = ((double)(ncols*2-ncap))/(ncols*nrows);
    	// value starts low, gets greater as the number captured increases
    	val += range*quant;
    	// make the other pieces avoid the enemy king.  This 
    	// influence has to be weaker than the desire to enclose
    	ChessCell k = kingLocation[whoseTurn];
    	if(k!=null)
    	{
    	CellStack occ = occupiedCells[whoseTurn^1];
    	for(int lim=occ.size()-1; lim>=0; lim--)
    	{	ChessCell op = occ.elementAt(lim);
    		double dis = G.distance(k.row, k.col, op.row, op.col);
    		val += quant/(dis+1);
    	}}
    	}	
    	return(val);
    }
    // score bonus for immobilizing things
    private double scoreImmobilizer(ChessCell c,int who,boolean chamelion)
    {	double val = 0;
    	for(int direction=CELL_FULL_TURN-1; direction>=0; direction--)
    	{
    		ChessCell adj = c.fastExitTo(direction);
    		if(adj!=null)
    		{
    			ChessChip top = adj.topChip();
    			if( (top!=null) 
    				&& (playerIndex(top)!=who)
    				// if testing for a chamelion acting as an immobilizer,
    				// only benefit if the victim is a real immobilizer
    				&& (!chamelion || (top.piece==ChessPiece.Immobilizer))
    				)
    			{
    				// opponent piece is immobilized, downgrade it.
    				val += top.piece.value/2.0;
    			}
    		}
    	}
    	return(val);
    }
    
    double handWeight = 1.2;
    public double simpleScore(int who)
    {	
    	double val=scoreStartingValue(who); 	
    	val += scoreSmotherKing(who);
    	if(variation==Variation.CrazyHouse)
    	{	double capval = 0;
    		ChessCell cap = captured[who^1];
    		for(int lim=cap.height()-1; lim>=0; lim--)
    		{
    			ChessChip chip = cap.chipAtIndex(lim);
        		ChessPiece piece = chip.piece;
        		capval += piece.value*handWeight;
    		}
    		val += capval;
    	}
    	return(val);
    }
    //
    // change whose turn it is, increment the current move number
    //
    public void setNextPlayer()
    {
        switch (board_state)
        {
        default:
        	throw G.Error("Move not complete, can't change the current player");
        case Puzzle:
            break;
        case Confirm:
        case Draw:
        case AcceptPending:
        case DeclinePending:
        case DrawPending:
        case Promote:
        case Filter:
        case Resign:
            moveNumber++; //the move is complete in these states
            setWhoseTurn(nextPlayer[whoseTurn]);
            return;
        }
    }

    /** this is used to determine if the "Done" button in the UI is live
     *
     * @return
     */
    public boolean DoneState()
    {	
        switch (board_state)
        {case Resign:
         case Confirm:
         case Draw:
         case Promote:
         case DrawPending:
         case AcceptPending:
         case DeclinePending:
            return (true);

        default:
            return (false);
        }
    }
    
    //
    // this is used by the UI to decide when to display the OFFERDRAW box
    //
    public boolean drawIsLikely()
    {	switch(board_state)
    	{
    	case DrawPending: return true;
    	case Play:
    	case AcceptOrDecline:
    		return((moveNumber - lastProgressMove)>10);
    	default: return(false);
    	}
    	
    }
    //
    // declare the game over, and the winner and loser
    //
    void setGameOver(boolean winCurrent,boolean winNext)
    {	if(winCurrent && winNext) { winCurrent=false; } // simultaneous win is a win for player2
    	win[whoseTurn]=winCurrent;
    	win[nextPlayer[whoseTurn]]=winNext;
    	setState(ChessState.Gameover);
    }
    public boolean gameOverNow() { return(board_state.GameOver()); }
    public boolean winForPlayerNow(int player)
    {	// return true if the conditions for a win exist for player right now
    	// we maintain the wins in doDone so no logic is needed here.
    	if(board_state.GameOver()) { return(win[player]); }
    	return(false);
    }
    // estimate the value of the board position.
    public double ScoreForPlayer(int player,boolean print)
    {  	double finalv=simpleScore(player);
    	if(print) { G.print("Eval "+player+" = "+finalv);}
    	return(finalv);
    }


    //
    // finalize all the state changes for this move.
    //
    public void acceptPlacement()
    {	
        pickedObject = null;
        castleMove = null;
        droppedDestStack.clear();
        dropState.clear();
        captureStack.clear();
        capeeStack.clear();
        pickedSourceStack.clear();
     }
    //
    // undo the drop, restore the moving object to moving status.
    //
    private void unDropObject()
    {
    G.Assert(pickedObject==null, "nothing should be moving");
    if(droppedDestStack.size()>0)
    	{
    	ChessCell dr = droppedDestStack.pop();
    	setState(dropState.pop());
    	switch(dr.rackLocation())
	    	{
	   		default: throw G.Error("Not expecting rackLocation %s",dr.rackLocation);
			case BoardLocation: 
				ChessChip ch = pickedObject = dr.removeTop();
				int ci = playerIndex(ch);
				G.Assert(ch.color==playerColor[ci],"matching color");
				occupiedCells[ci].remove(dr,false); 
				emptyCells.QRPush(dr);
				if(pickedObject.isKing())
				{
					kingLocation[ci] = getSource();
				}
				dr.lastPlaced = previousLastEmptied;
				lastPlacedIndex--;
				undoCaptures(); 
				break;
			case White_Chip_Pool:	// treat the pools as infinite sources and sinks
			case Black_Chip_Pool:	
			case White_Captured:
			case Black_Captured:
				pickedObject = dr.removeTop();
				break;	// don't add back to the pool
	    	
	    	}
	    	}
    }
    // 
    // undo the pick, getting back to base state for the move
    //
    private void unPickObject()
    {	ChessChip po = pickedObject;
    	if(po!=null)
    	{
    		ChessCell ps = pickedSourceStack.pop();
    		switch(ps.rackLocation())
    		{
    		default: throw G.Error("Not expecting rackLocation %s",ps.rackLocation);
    		
    		case Black_Captured:
    		case White_Captured:
    			if(variation==Variation.CrazyHouse)
    				{
    				po = pickedObject = pickedObject.changeColor();
    				}
				//$FALL-THROUGH$
			case White_Chip_Pool:
    		case Black_Chip_Pool:
    			if(pickedIndex<0) { ps.addChip(po); } else { ps.insertChipAtIndex(pickedIndex,po); }
        		pickedIndex = -1;
    			break;
    		case BoardLocation: 
    				ps.addChip(po);
    				int ci = playerIndex(po);
    				G.Assert(po.color==playerColor[ci],"matching color");
    				ps.lastEmptied = previousLastEmptied;
    				previousLastEmptied = -1;
    				emptyCells.QRRemove(ps);
       				occupiedCells[ci].push(ps);
       				break;
    		}
    		pickedObject = null;
     	}
     }
    
    // return the cell where an en pass capture would be legal
    private ChessCell canCaptureEnpass(int who)
    {	int prev = who^1;
    	ChessCell dest = lastDest[prev];
    	if(dest!=null)
    	{
    	ChessChip top = dest.topChip();
    	if((top!=null)&&(top.piece==ChessPiece.Pawn))
    	{
    		ChessCell src = lastSrc[prev];
    		if((src.rackLocation()==ChessId.BoardLocation) && Math.abs(src.row-dest.row)==2 && src.row==pawnStartingRow(prev)) { return(dest);}
    	}}
    	return(null);
    }
    
    private ChessCell canCaptureEnPass(ChessCell from, ChessCell to,int who)
    {	ChessCell victim = canCaptureEnpass(who);
    	if((victim!=null) && (from.row==victim.row) && (to.col==victim.col)) { return(victim); }
    	return(null);
    }
    private void doIndirectCaptures(ChessCell from,ChessCell to,ChessPiece pieceType,int who,replayMode replay,boolean chamelion)
    {	if(to.onBoard)	// ignore suicide moves
    	{
		switch(pieceType)
		{
		case Pawn:
			// normal chess pawn can capture en passe
			ChessCell victim = canCaptureEnPass(from,to,who);
			if(victim!=null)
				{
				doCapture(victim,replay);
				}
			break;
		case Withdrawer:
			{ int dir = findDirection(to,from);
			  ChessCell adj = from.exitTo(dir);
			  if(adj!=null)
			  {
				  ChessChip top = adj.topChip();
				  if((top!=null) && ((playerIndex(top)!=who)) && (!chamelion||(top.piece==pieceType)))
				  {	doCapture(adj,replay);
				  }
			  }
			}
			break;
		case Coordinator:
			{
			ChessCell king = kingLocation[who];
			if(king!=null)
			{
			ChessCell c1 = getCell(king.col,to.row);
			ChessChip c1top = c1.topChip();
			if((c1top!=null) && (playerIndex(c1top)!=who) && (!chamelion||(c1top.piece==pieceType)))
				{ doCapture(c1,replay); 
				}
			ChessCell c2 = getCell(to.col,king.row);
			ChessChip c2top = c2.topChip();
			if((c2top!=null) && (playerIndex(c2top)!=who) && (!chamelion||(c2top.piece==pieceType))) 
				{ doCapture(c2,replay); 
				}
			}}
			break;
		case LongLeaper:
			{	int dir = findDirection(from,to);
				ChessCell next = from;
				while( (next=next.exitTo(dir))!=to)
				{	ChessChip top = next.topChip();
					if((top!=null) && (playerIndex(top)!=who) && (!chamelion||(top.piece==pieceType))) 
					{ doCapture(next,replay); 
					}
				}
			}
			break;
		case CustodialPawn:
			{
				for(int direction : rookDirections)
				{	ChessCell adj = to.exitTo(direction);
					if(adj!=null)
					{	ChessChip top = adj.topChip();
						if((top!=null) && (playerIndex(top)!=who))
						{	ChessCell next = adj.exitTo(direction);
							if(next!=null)
							{	ChessChip nextTop = next.topChip();
								if((nextTop!=null) && (playerIndex(nextTop)==who)  && (!chamelion||(top.piece==pieceType)))
								{	doCapture(adj,replay);
								}
							}
						}
					}
				}
			}
			break;
		case Chamelion:
			doIndirectCaptures(from,to,ChessPiece.Withdrawer,who,replay,true);
			doIndirectCaptures(from,to,ChessPiece.Coordinator,who,replay,true);
			doIndirectCaptures(from,to,ChessPiece.LongLeaper,who,replay,true);
			if((from.col==to.col)||(from.row==to.row))
				{ // capture pawns only if moving like a pawn
				  doIndirectCaptures(from,to,ChessPiece.CustodialPawn,who,replay,true);
				}
			break;
		default: break;
		}
    	}
    }
    // 
    // drop the floating object.
    //
    private void dropObject(ChessCell c,int index,replayMode replay)
    {   //G.Assert(pickedObject!=null,"pickedObject should not be null"); 	    		
    	switch(c.rackLocation())
		{
		default: throw G.Error("Not expecting rackLocation %s",c.rackLocation);
		case BoardLocation:
			boolean isCapture = c.topChip()!=null;
    		if(isCapture)
    			{	doCapture(c,replay);
    			}
    		
			c.addChip(pickedObject);
			int ci = playerIndex(pickedObject);
			//G.Assert(pickedObject.color==playerColor[ci],"matching color");
			emptyCells.QRRemove(c);
			occupiedCells[ci].push(c);
			previousLastPlaced = c.lastPlaced;
			c.lastPlaced = lastPlacedIndex;
			lastPlacedIndex++;
			if(pickedObject.isKing())
			{	kingLocation[ci] = c;
			}
    		if(isCapture && (variation==Variation.Atomic))
			{
    			ChessChip top = null;
    			for(int dir=c.geometry.n-1;  dir>=0; dir--)
    			{
    				ChessCell d = c.exitTo(dir);
    				if(d!=null && ((top=d.topChip())!=null) && (top.piece!=ChessPiece.Pawn))
    				{
    					doCapture(d,replay);
    				}
    			}
    			doCapture(c,replay);	// capture the capturing piece last
			}
			break;
		case Black_Captured:
		case White_Captured:
			if(index>=0) { c.insertChipAtIndex(index,pickedObject); }
			else { c.addChip(pickedObject); }
	      	pickedIndex = -1;
			break;
		case White_Chip_Pool:
		case Black_Chip_Pool:	break;	// don't add back to the pool
		}
    	dropState.push(board_state);
       	droppedDestStack.push(c);
       	pickedObject = null;
     }

    private void pickObject(ChessCell c,int lvl)
    {	//G.Assert(pickedObject==null,"pickedObject should be null");
    	//G.Assert(!c.isEmpty(),"should have a chip");
    	switch(c.rackLocation())
    	{
		default: throw G.Error("Not expecting rackLocation %s",c.rackLocation);
		case BoardLocation: 
			
			ChessChip ch = pickedObject = c.removeTop();
			int ci = playerIndex(ch);
			//G.Assert(ch.color==playerColor[ci],"matching color");
			occupiedCells[ci].remove(c,false);
			emptyCells.QRPush(c);
			previousLastEmptied = c.lastEmptied;
			c.lastEmptied = lastPlacedIndex;
			break;
		case White_Captured:
		case Black_Captured:
		case White_Chip_Pool:
		case Black_Chip_Pool:	
			pickedObject = lvl<0 ? c.topChip() : c.removeChipAtIndex(lvl);
			pickedIndex = lvl;
			break;	// don't add back to the pool
    	
    	}
    	pickedSourceStack.push(c);
   }

    //
    // true if col,row is the place where something was dropped and not yet confirmed.
    // this is used to mark the one square where you can pick up a marker.
    //
    public boolean isDest(ChessCell cell)
    {	return(droppedDestStack.top()==cell);
    }
    //
    // get the last dropped dest cell
    //
    public ChessCell getDest() 
    { return(droppedDestStack.top()); 
    }
    
    public ChessCell getPrevDest()
    {
    	return(lastDest[1^whoseTurn]);
    }
    public ChessCell getPrevSource()
    {	return(lastSrc[1^whoseTurn]);
    }
    
	//get the index in the image array corresponding to movingObjectChar 
    // or HitNoWhere if no moving object.  This is used to determine what
    // to draw when tracking the mouse.  Returns +100 if a king is the moving object.
    // Caution! This method is called in the mouse process
    public int movingObjectIndex()
    {	ChessChip ch = pickedObject;
    	if(ch!=null)
    		{ int nn = ch.chipNumber();
    		  return(nn);
    		}
        return (NothingMoving);
    }
   // get a cell from a partucular source
    public ChessCell getCell(ChessId source,char col,int row)
    {
        switch (source)
        {
        default:
        	throw G.Error("Not expecting source %s", source);
        case BoardLocation:
        	return(getCell(col,row));
        case White_Captured:
        	return(captured[White_Chip_Index]);
        case Black_Captured:
        	return(captured[Black_Chip_Index]);
       }
    }
    //
    // get the local cell which is the same role as c, which might be on
    // another instance of the board
    public ChessCell getCell(ChessCell c)
    {
    	return((c==null)?null:getCell(c.rackLocation(),c.col,c.row));
    }

    //
    // in the actual game, picks are optional; allowed but redundant.
    //

    private void setNextStateAfterDrop(boolean promote)
    {
    	switch (board_state)
        {
        default:
        	throw G.Error("Not expecting drop in state %s", board_state);
        case Confirm:
        case Draw:
        	setNextStateAfterDone(!robotBoard); 
        	break;
        case Check:
		case Play:
			selectedForPromotion = null;
        	if((variation==Variation.Atomic) && (kingLocation[whoseTurn]==null))
        	{	// trashed our own king
        		setGameOver(false,true);
        	}
        	else if(!robotBoard && attackingKing(whoseTurn))
        	{
        	setState(ChessState.Check);
        	}
        	else if (promote) 
        	{ selectedForPromotion = ChessChip.getChip(ChessPiece.Queen,playerColor[whoseTurn],true);
        	  setState(ChessState.Promote); 
        	}
        	else 
        	{
  			setState(ChessState.Confirm);
        	}
			break;
        case Filter:
        	break;
        case Puzzle:
			acceptPlacement();
            break;
        }
    }
    //	
    //true if col,row is the place where something was picked up.  This is used
    // by the board display to provide a visual marker where the floating chip came from.
    //
    public boolean isSource(ChessCell c)
    {	return(getSource()==c);
    }
    public ChessCell getSource()
    {
    	return((pickedSourceStack.size()>0) ?pickedSourceStack.top() : null);
    }
    
    // the second source is the previous stage of a multiple jump
    public boolean isSecondSource(ChessCell cell)
    {	int h =pickedSourceStack.size();
    	return((h>=2) && (cell==pickedSourceStack.elementAt(h-2)));
    }

    //
    // we don't need any special state changes for picks.
    //
    private void setNextStateAfterPick()
    {
    }
    
    private void setNextStateAfterDone(boolean strict)
    {
       	switch(board_state)
    	{

    	default: throw G.Error("Not expecting state %s",board_state);
    	case Gameover: 
    		break;
        case DrawPending:
        	lastDrawMove = moveNumber;
        	setState(ChessState.AcceptOrDecline);
        	break;
    	case AcceptPending:
        case Draw:
        	setGameOver(false,false);
        	break;
        case Filter:	// filter moves for checkmate test
        	break;
    	case Confirm:
    	case Promote:
       	case DeclinePending:
       	case Puzzle:
    	case Play:
    		if((variation==Variation.Horde) && (occupiedCells[hordePlayer()].size()==0))
    			{ // the horde has been completely captured, black wins
    			  boolean hordeToMove = (whoseTurn==hordePlayer());
    			  setGameOver(!hordeToMove,hordeToMove);
    			}
    		else if(kingMissing(whoseTurn)) 
    			{ setGameOver(false,true); 
    			}
    		else if(kingMissing(1^whoseTurn))
    			{ setGameOver(true,false); 
    			}
    		else if(hasSimpleMoves())
    			{
    			  if(!strict) 
    			  { // the robot plays a slightly different game, where
    				// checks don't exist and the king is actually captured
    				// to win the game. This results in the same attacking
    				// and winning moves, without the cost of checking for
    				// check and checkmate.
    				setState(ChessState.Play); 
    			  }
    			  else 
    			  {
    			  setState(ChessState.Filter);
    			  if(attackingKing(whoseTurn))
    				{
    				 if(hasEscapeCheckMoves())
    				 {
    					 setState(ChessState.Check);
    				 }
    				 else { setGameOver(false,true); }
    				}
    				else if(hasEscapeCheckMoves())		// has moves that do not result in check
    				{setState(ChessState.Play); 
    				}
    				else { setGameOver(false,false); }	// stalemate
    			  }
    			}
    		else { setGameOver(false,false); } // no moves, stalemate
     		break;
    	}

    }

    private void doDone(replayMode replay,boolean strict)
    {	ChessCell dest = getDest();
    	ChessCell src = getSource();
    	lastDest[whoseTurn] = dest;
    	lastSrc[whoseTurn] = src;
    	if(captureStack.size()>0) { lastProgressMove = moveNumber; }

      	if(dest!=null)
      	{
    	ChessChip lastMoved = dest.topChip();
    	if(lastMoved!=null)
    	{
    	switch(lastMoved.piece)
    	{
    	default: break;
    	case King: 	
	    	{	int dcol = dest.col-src.col;
	    		kingHasMoved[whoseTurn]=true; 
	    		switch(variation)
	    		{
	    		case Chess960: break;
	    		default:
	    		case Atomic:
	    		case Chess:
	    		if(dcol==2)
	    		{	// castle king side
	    			ChessCell rd = dest.exitTo(CELL_LEFT);
	    			ChessCell rf = dest.exitTo(CELL_RIGHT);
	    			rd.addChip(rf.removeTop());
	    			occupiedCells[whoseTurn].remove(rf,false);
	    			emptyCells.QRRemove(rd);
	    			occupiedCells[whoseTurn].push(rd);
	    			emptyCells.QRPush(rf);
	    			if(replay.animate)
	    			{
	    				animationStack.push(rf);
	    				animationStack.push(rd);
	    			}
	    		}
	    		else if(dcol==-2)
	    		{	// castle queen side
	    			ChessCell rd = dest.exitTo(CELL_RIGHT);
	    			ChessCell rf = dest.exitTo(CELL_LEFT).exitTo(CELL_LEFT);
	    			rd.addChip(rf.removeTop());
	    			occupiedCells[whoseTurn].remove(rf,false);
	    			emptyCells.QRRemove(rd);
	    			occupiedCells[whoseTurn].push(rd);
	    			emptyCells.QRPush(rf);
	    			if(replay.animate)
	    			{
	    				animationStack.push(rf);
	    				animationStack.push(rd);
	    			}
	    		}
	    	}}
    				break;
    	case Rook:	if(src.row==startingRow(whoseTurn))
    				{	if(src.col==kingRookCol)
    					{
    					kingRookHasMoved[whoseTurn] = true;
    					}
    					else if(src.col==queenRookCol)
    					{ queenRookHasMoved[whoseTurn] = true;
    					}
    				}
    				break;
    	case Pawn:	// possible promotion
    		if(board_state==ChessState.Promote)
    		{ 	// handle chess pawn promotion
        		dest.removeTop();
        		ChessId color = playerColor[whoseTurn];
        		
        		// add the special promoted pawn as a flag, and capture it
        		// then replace the spot with a queen
        		dest.addChip(ChessChip.getChip(ChessPiece.Pawn,color,true));
        		doCapture(dest,replay);
        		dest.addChip(selectedForPromotion);
        		selectedForPromotion = null;
     			emptyCells.QRRemove(dest);
           		occupiedCells[whoseTurn].push(dest);

        		checkOccupied();
        		if(replay.animate)
        		{	
        		    animationStack.push(captured[whoseTurn]);
        		    animationStack.push(dest);
        		}
            	lastProgressMove = moveNumber; 
        		}
    	}}}
  		doRobotCapture();
      	acceptPlacement();

        if (board_state==ChessState.Resign)
        {	setGameOver(false,true);
        }
        else
        {	setNextPlayer(); 
        	setNextStateAfterDone(strict); 
        }
    }

    private void doCapture(ChessCell mid,replayMode replay)
    {	
    	ChessChip ch = mid.removeTop();
    	int capee = playerIndex(ch);
		occupiedCells[capee].remove(mid,false);
		emptyCells.QRPush(mid);
		captureStack.push(mid);
		capeeStack.push(capee);
		captured[capee].addChip(ch);
		mid.lastContents = ch;
		mid.lastCaptured = lastPlacedIndex;
		if(ch.isKing())
		{
			kingLocation[capee]=null;
		}
		if(replay.animate)
		{	animationStack.push(mid);
			animationStack.push(captured[capee]);
		}
    }
    private void undoCaptures()
    {	while(captureStack.size()>0)
    	{
    	undo1Capture();
    	}
    }
    private void undo1Capture()
    {
    	ChessCell cap = captureStack.pop();
    	boolean startedEmpty = cap.isEmpty();
    	int capee = capeeStack.pop();
		ChessChip chip = captured[capee].removeTop();
		cap.addChip(chip);
		if(chip.isKing())
		{
			kingLocation[capee] = cap;
		}
		if(startedEmpty) { emptyCells.QRRemove(cap); } 
		occupiedCells[capee].push(cap);
    }
    
    private void doRobotCapture()
    {
		if(robotBoard)
		{	int cs = captureStack.size();
			if(cs>0)
			{
        	for(int i=0;i<cs;i++)
        		{ robotLast.push(captureStack.pop()); 
        		  robotCapture.push(capeeStack.pop());
        		}
			}
			robotCapture.push(cs);
		}
    }
    public void addDropAnimation(ChessCell src,ChessCell dest,replayMode replay)
    {
    	if(replay.animate)
		{
			animationStack.push(src);
			if((variation==Variation.Atomic) && (dest.topChip()!=null))
			{
				ChessCell proxy = new ChessCell(dest);
				proxy.removeTop();
				proxy.addChip(pickedObject);
				animationStack.push(proxy);
			}
			else
			{
			animationStack.push(dest);
			}
		}
    }
    public boolean Execute(commonMove mm,replayMode replay)
    {	ChessMovespec m = (ChessMovespec)mm;
        if(replay.animate) { animationStack.clear(); }
       // System.out.println("E "+m+" for "+whoseTurn);
        checkOccupied();
        switch (m.op)
        {
        case MOVE_SELECT:
        	{	
        	ChessChip chip = ChessChip.getChip(ChessPiece.allValues[m.from_row],getPlayerColor(whoseTurn),true);
        	selectedForPromotion = chip;
        	m.chip = chip;
        	}
        	break;
        case MOVE_STALEMATE:
        	setState(ChessState.AcceptPending);
        	break;
        case MOVE_DONE:

         	doDone(replay,!robotBoard);

            break;
        case MOVE_SUICIDE:
        	{
			ChessCell src = getCell(m.source, m.from_col, m.from_row);
			doCapture(src,replay);
			setNextStateAfterDrop(false);
        	}
        	break;

        case MOVE_CASTLE:
        	{
           	// castles are coded as though the king were going to capture its own rook.
        	// chess960 castles such that the king and rook end in the same positions
        	// as castling in normal chess, regardless how that translates into moves
        	// of the king and rook.
        	if(pickedObject!=null) 
        		{ //G.Assert(pickedObject.isKing(),"not the king");
        		  unPickObject();
        		}
        	ChessCell king = getCell(m.from_col,m.from_row);
        	ChessCell rook = getCell(m.to_col,m.to_row);
        	ChessChip r = rook.topChip();
        	//G.Assert(r.piece==ChessPiece.Rook && k.piece==ChessPiece.King,"incorrect pieces");
        	rook.removeTop();
        	pickObject(king,-1);
        	
        	ChessCell rdest =null;
        	ChessCell kdest =null;
        	if(rook.col<king.col)
        	{
        		// queen side castle
        		rdest = getCell(OOO_ROOK ,rook.row);
        		kdest = getCell(OOO_KING ,rook.row);
        	}
        	else 
        	{	// king side castle
        		rdest = getCell(OO_ROOK,rook.row);
        		kdest = getCell(OO_KING,rook.row);
        	}
    		rdest.addChip(r);
    		dropObject(kdest,0,replay);

    		emptyCells.QRRemove(rdest);
    		occupiedCells[whoseTurn].remove(rook,false);
    		occupiedCells[whoseTurn].push(rdest);
    		emptyCells.QRPush(rook);
    		if(replay.animate)
    		{
    			animationStack.push(rook);
    			animationStack.push(rdest);
        	}
        	kingHasMoved[whoseTurn] = true;		// sometimes it makes no apparent move, but it has
        	castleMove = m;
        	setState(ChessState.Confirm);
        	}
        	break;

        case MOVE_BOARD_BOARD:
        	switch(board_state)
        	{	default: throw G.Error("Not expecting robot in state %s",board_state);
        		case Check:
        		case Filter:
        		case Play:
        			//G.Assert(pickedObject==null,"something is moving");
        			ChessCell src = getCell(m.source, m.from_col, m.from_row);
        			ChessCell dest = getCell(m.dest,m.to_col,m.to_row);
           			pickObject(src,-1);
           			ChessChip po = pickedObject;
           			addDropAnimation(src,dest,replay);
           			
        			m.chip = pickedObject;
        			doIndirectCaptures(src,dest,pickedObject.piece,whoseTurn,replay,false);
        			dropObject(dest,0,replay); 
        			if((board_state==ChessState.Check)
        				&& attackingKing(whoseTurn))
        					{ setGameOver(false,true); 	// we didn't escape check
         	        		}
        			else {
        				boolean promote = (dest.row==startingRow(1^whoseTurn) 
        									&& po.piece==ChessPiece.Pawn
        									&& dest.topChip()!=null);	// atomic chess it explodes!
        				setNextStateAfterDrop(promote);
        			}
        			break;
        	}
        	break;
        case MOVE_DROPB:
			{
			ChessCell dest = getCell(ChessId.BoardLocation, m.to_col, m.to_row);
			ChessCell src = getSource();
			ChessChip po = pickedObject;
        	//G.Assert(po!=null,"something is moving");
			if(dest==src) 
            	{ 
            	  unPickObject(); 

            	} 
            	else
            		{
          			
           			
          			 
        			if(board_state!=ChessState.Puzzle) 
        				{doIndirectCaptures(src,dest,pickedObject.piece,whoseTurn,replay,false);
        				}
            			
               		if(replay==replayMode.Single)
        			{
        			addDropAnimation(src,dest,replay);
        			}
    
               		dropObject(dest,0,replay);
            		boolean promote = po.piece==ChessPiece.Pawn 
            				&& dest.row==startingRow(1^whoseTurn)
            				&& dest.topChip()!=null;	// atomic chess it explodes
            		setNextStateAfterDrop(promote);
             		}
			}
            break;

        case MOVE_PICKB:
        	// come here only where there's something to pick, which must
        	// be a temporary p
        	{
        	ChessCell dest = getCell(m.from_col,m.from_row);
        	if(isDest(dest))
        		{ 
        		if(castleMove!=null)
        		{
        			// very special case
        			
                	ChessCell king = getCell(castleMove.from_col,castleMove.from_row);
                	ChessCell rook = getCell(castleMove.to_col,castleMove.to_row);
                	ChessCell rdest =null;
                	if(rook.col<king.col)
                	{
                		// king side castle
                		rdest = getCell(OOO_ROOK,rook.row);
                	}
                	else 
                	{	// queen side castle
                		rdest = getCell(OO_ROOK,rook.row);
                	}
                	unDropObject();
                	rook.addChip(rdest.removeTop());
                	occupiedCells[whoseTurn].remove(rdest,false);
                 	emptyCells.QRRemove(rdest);
                   	occupiedCells[whoseTurn].push(rook);
                	emptyCells.QRPush(rook);
                	castleMove = null;
                	kingHasMoved[whoseTurn]=false;
       			
        		}
        		else {
        		unDropObject(); 
        		}}
        	else 
        		{ pickObject(getCell(ChessId.BoardLocation, m.from_col, m.from_row),-1);
        		  m.chip = pickedObject;
         		}
        	}
            break;

        case MOVE_DROP: // drop on chip pool;
        	{
        	ChessCell c = getCell(m.source, m.to_col, m.to_row);
        	if(c==getSource())
        	{	
        		unPickObject();
        	}
        	else
        	{
            dropObject(c,c.height()-1,replay);
            setNextStateAfterDrop(false);
            if(replay==replayMode.Single)
			{
			animationStack.push(getSource());
			animationStack.push(c);
			}}}
            break;


        case MOVE_PICK:
        	{
        	ChessCell c = getCell(m.source, m.from_col, m.from_row);
        	if(c==getDest()) { unDropObject(); }
        	else {pickObject(c,m.from_row);
        		  if(variation==Variation.CrazyHouse)
        		  {
        			  pickedObject = pickedObject.changeColor();
        		  }
            	  setNextStateAfterPick();
        		}
        	}
            break;


        case MOVE_START:
            setWhoseTurn(m.player);
            acceptPlacement();
            
            unPickObject();
            // standardize the gameover state.  Particularly importing if the
            // sequence in a game is resign/start
            setState(ChessState.Puzzle);
            {	boolean win1 = winForPlayerNow(whoseTurn);
            	boolean win2 = winForPlayerNow(1^whoseTurn);
            	if(win1 || win2) { setGameOver(win1,win2); }
            	else
            	{  setNextStateAfterDone(true); 
            	}
            }
            break;
        case MOVE_OFFER_DRAW:
        	// note that if you get this far, do the draw stuff even if canOfferDraw is false.
        	// its required that the UI and move generators take care to only allow draw offers when
        	// they are allowed.  The robot search can get here repeatedly when searching variations.
        	{ 			
        	if(board_state==ChessState.DrawPending) { setState(dropState.pop()); }
        	else { dropState.push(board_state);
        			setState(ChessState.DrawPending);
        		}}
        	break;
        case MOVE_ACCEPT_DRAW:
           	switch(board_state)
        	{	
        	case AcceptPending: 	// cancel accept and revert to neutral
        		setState(ChessState.AcceptOrDecline); 
        		break;
           	case AcceptOrDecline:
           	case DeclinePending:	// accept pending
           		setState(ChessState.AcceptPending); 
           		break;
        	default: throw G.Error("Not expecting %s",board_state);
        	}
           	break;
        case MOVE_DECLINE_DRAW:
        	switch(board_state)
        	{	
        	case DeclinePending:	// cancel decline and revert to neutral
        		setState(ChessState.AcceptOrDecline); 
        		break;
        	case AcceptOrDecline:
        	case AcceptPending: setState(ChessState.DeclinePending); break;
        	default: throw G.Error("Not expecting %s",board_state);
        	}
        	break;
        case MOVE_RESIGN:
        	setState(unresign==null?ChessState.Resign:unresign);
            break;
        case MOVE_EDIT:
    		acceptPlacement();
            // standardize "gameover" is not true
            setState(ChessState.Puzzle);
 
            break;
		case MOVE_LOSEGAMEONTIME:
			setGameOver(false,true);
			break;
		case MOVE_OTHERRESIGN:	// the player not on move resigned
		case MOVE_GAMEOVERONTIME:
			setGameOver(true,false);
			break;

		case MOVE_DROPCAPTIVE:
			{
			ChessCell dest = getCell(m.to_col,m.to_row);
			//G.Assert(dest.topChip()==null,"should be empty");
			ChessCell src = getCell(m.source,m.from_col,m.from_row);
			if(pickedObject==null)
			{
			pickObject(src,m.from_row);		
			m.chip = pickedObject;
			if(pickedObject.promoted)
			{
   	    	if(pickedObject.piece!=ChessPiece.Pawn){
   	    		pickedObject = ChessChip.getChip(ChessPiece.Pawn,pickedObject.color,false);
   	    	}
   	    	else {
   	    		G.Error("shouldn't pick a promoted pawn");
   	    	}}
			pickedObject = pickedObject.changeColor();
			}
			dropObject(dest,0,replay);
			setNextStateAfterDrop(false);
			}
			break;
        default:
        	cantExecute(m);
        }

        checkOccupied();

        return (true);
    }

    // legal to hit the chip storage area
    public boolean LegalToHitChips(int player,ChessCell cell,Hashtable<ChessCell,ChessMovespec>targets)
    {
        switch (board_state)
        {
        default:
        	throw G.Error("Not expecting state %s", board_state);
        case Confirm:
        case Promote:
        	return(cell==getDest());
        case Play: 
        case Draw:
        case Filter:
		case Gameover:
		case Resign:
		case AcceptOrDecline:
		case DeclinePending:
		case DrawPending:
		case AcceptPending:
		case Check:
			return(cell==getSource() || targets.get(cell)!=null);
        case Puzzle:
        	int pi = variation==Variation.CrazyHouse ? player^1 : player;
        	return((pickedObject==null)?true:(pi==playerIndex(pickedObject)));
        }
    }
  

    public boolean legalToHitBoard(ChessCell cell,Hashtable<ChessCell,ChessMovespec>targets)
    {	
        switch (board_state)
        {
        case Filter:
        case Check:
 		case Play:
 			return(isSource(cell)||targets.get(cell)!=null);
 		case Resign:
		case Gameover:
		case AcceptOrDecline:
		case DeclinePending:
		case AcceptPending:
		case DrawPending:
			return(false);
		case Confirm:
		case Promote:
		case Draw:
			return(isDest(cell));
        default:
        	throw G.Error("Not expecting state %s", board_state);
        case Puzzle:
        	return(pickedObject==null?!cell.isEmpty():true);
        }
    }
  public boolean canDropOn(ChessCell cell)
  {		ChessCell top = (pickedObject!=null) ? pickedSourceStack.top() : null;
  		return((pickedObject!=null)				// something moving
  			&&(top.onBoard 			// on the main board
  					? (cell!=top)	// dropping on the board, must be to a different cell 
  					: (cell==top))	// dropping in the rack, must be to the same cell
  				);
  }
 
  private ChessPlay robot = null;
  public void initRobotValues(ChessPlay p)
  {
	  robot = p;
  }
 /** assistance for the robot.  In addition to executing a move, the robot
    requires that you be able to undo the execution.  The simplest way
    to do this is to record whatever other information is needed before
    you execute the move.  It's also convenient to automatically supply
    the "done" confirmation for any moves that are not completely self
    executing.
    */
    public void RobotExecute(ChessMovespec m,boolean strict)
    {	//G.print("R "+m);
    	RobotExecute0(m,strict);
    }
    private void RobotExecute0(ChessMovespec m,boolean strict)
    {
    	robotState.push(board_state);
        robotLast.push(lastDest[whoseTurn]);
        robotLast.push(lastSrc[whoseTurn]);
        robotCapture.push(kingHasMoved[whoseTurn]?1:0);
        robotCapture.push(kingRookHasMoved[whoseTurn]?1:0);
        robotCapture.push(queenRookHasMoved[whoseTurn]?1:0);
        robotCapture.push(pickedIndex);
        robotDepth++;
        
      
        if (Execute(m,replayMode.Replay))
        {	
     	
            if (m.op == MOVE_DONE)
            {
            }
            else if ((board_state==ChessState.Filter) || DoneState())
            {	if((robotDepth<=6) && (repeatedPositions.numberOfRepeatedPositions(Digest())>1))
            		{
            		// this check makes game end by repetition explicitly visible to the robot
            		setGameOver(false,false);
            		doRobotCapture(); 
            		}
            else { doDone(replayMode.Replay,strict); }
            }
            else { doRobotCapture(); }
         }
        checkOccupied();
    }
 

   //
   // un-execute a move.  The move should only be un-executed
   // in proper sequence, and if it was executed by the robot in the first place.
   // If you use monte carlo bots with the "blitz" option this will never be called.
   //
    public void UnExecute(ChessMovespec m)
    {	//G.print("U "+m);
    	UnExecute0(m);
    }
    int step = 0;
    private void UnExecute0(ChessMovespec m)
    {
    	checkOccupied();
    	robotDepth--;
        ChessCell dest=null;
        ChessCell src = null;
        if(whoseTurn!=m.player)
        {  	moveNumber--;
        	setWhoseTurn(m.player);
        }
        int cap = robotCapture.pop();
        int capCount = cap;
        if(cap>0)
        {	
        	while(cap-- > 0)
        	{	captureStack.push(robotLast.pop());
        		capeeStack.push(robotCapture.pop());
        	}
        }
        switch (m.op)
        {
   	    default:
   	    	cantUnExecute(m);
        	break;
   	    case MOVE_DROPCAPTIVE:
   	    	{
   	    	dest = getCell(m.to_col,m.to_row);
   	    	src = getCell(m.source,m.from_col,m.from_row);
   	    	pickObject(dest,0);
   	    	pickedObject = m.chip;	// restore the original
   	    	dropObject(src,m.from_row,replayMode.Replay);
   	    	acceptPlacement();
   	    	}
   	    	break;
   	    case MOVE_CASTLE:
   	    	{
   	       	ChessCell king = getCell(m.from_col,m.from_row);
        	ChessCell rook = getCell(m.to_col,m.to_row);        	
        	ChessCell rdest =null;
        	ChessCell kdest =null;
        	if(rook.col<king.col)
        	{
        		// queen side castle
        		rdest = getCell(OOO_ROOK,rook.row);
        		kdest = getCell(OOO_KING,rook.row);
        	}
        	else 
        	{	// king side castle
        		rdest = getCell(OO_ROOK,rook.row);
        		kdest = getCell(OO_KING,rook.row);
        	}
    		pickObject(kdest,-1);
    		rook.addChip(rdest.removeTop());
    		dropObject(king,0,replayMode.Replay);
    		occupiedCells[whoseTurn].remove(rdest,false);
    		emptyCells.QRRemove(rook);
    		occupiedCells[whoseTurn].push(rook);
    		emptyCells.QRPush(rdest);
    		acceptPlacement();
   	    	}
    
   	    	break;
        case MOVE_STALEMATE:
        case MOVE_DONE:
           break;
        case MOVE_SUICIDE:
        	// unusual case, suicide moves capture our own pieces
        	break;
        case MOVE_BOARD_BOARD:
       			{
    			//G.Assert(pickedObject==null,"something is moving");
    			dest = getCell(m.dest, m.to_col, m.to_row);
    			if(variation==Variation.Atomic)
    			{
    				if(capCount>0)
    				{	// unusual case, the capture is a pawn promotion
    					if(dest.topChip()==null) 
    						{ 
	    					// was a capturing move, undo the final capture which was 
	    					// the capturing piece
	    					undo1Capture();
    						}
    				}
    			}
    			pickObject(dest,-1);
    			ChessChip moved = pickedObject;
    			src = getCell(m.source, m.from_col,m.from_row);
   			    dropObject(src,0,replayMode.Replay); 
   			    undoCaptures();
   			    acceptPlacement();
   			    
   			    switch(variation)
   			    {
   			    case Chess960: break;
   			    default:
   			    case Atomic:
   			    case Chess:
	   			    if(moved.piece==ChessPiece.King)
	   			    {
	   			    	int dcol = dest.col-src.col;
	   		    		if(dcol==2)
	   		    		{	// castle king side
	   		    			ChessCell rf = dest.exitTo(CELL_LEFT);
	   		    			ChessCell rd = dest.exitTo(CELL_RIGHT);
	   		    			rd.addChip(rf.removeTop());
	   		    			occupiedCells[whoseTurn].remove(rf,false);
	   		    			emptyCells.QRRemove(rd);
	   		    			occupiedCells[whoseTurn].push(rd);
	   		    			emptyCells.QRPush(rf);
	   		    		}
	   		    		else if(dcol==-2)
	   		    		{	// castle queen side
	   		    			ChessCell rf = dest.exitTo(CELL_RIGHT);
	   		    			ChessCell rd = dest.exitTo(CELL_LEFT).exitTo(CELL_LEFT);
	   		    			rd.addChip(rf.removeTop());
	   		    			occupiedCells[whoseTurn].remove(rf,false);
	   		    			emptyCells.QRRemove(rd);
	   		    			occupiedCells[whoseTurn].push(rd);
	   		    			emptyCells.QRPush(rf);
	   		    		}
	   			    }
   			    	break;
   			    
     			}}

        	break;
 
        case MOVE_RESIGN:
        case MOVE_ACCEPT_DRAW:
        case MOVE_DECLINE_DRAW:
        case MOVE_OFFER_DRAW:
            break;
        }
        
        setState(robotState.pop());
        
        if(capCount>0)
        {
   		undoCaptures();
    		
   		if(dest!=null)
            {	
   			// if the promotion move is also a capture, there are two chips
			// stacked, the original occupant and the capturing pawn.
			ChessChip newtop = dest.chipAtIndex(1);
			ChessId color = playerColor[whoseTurn];
        	if(newtop==ChessChip.getChip(ChessPiece.Pawn,color,true))
        		{
        		dest.removeChipAtIndex(1);
           		occupiedCells[playerIndex(newtop)].remove(dest,false);
         		if(dest.topChip()==null) {  emptyCells.QRPush(dest); }
           		src.removeTop();
        		src.addChip(ChessChip.getChip(ChessPiece.Pawn,color,false));
        		}      
            }
        }
        lastSrc[whoseTurn] = robotLast.pop();
        lastDest[whoseTurn] = robotLast.pop();
        pickedIndex = robotCapture.pop();
        queenRookHasMoved[whoseTurn] = robotCapture.pop()!=0;
        kingRookHasMoved[whoseTurn] = robotCapture.pop()!=0;
        kingHasMoved[whoseTurn] = robotCapture.pop()!=0;
        checkOccupied();
  }

private void loadHash(CommonMoveStack all,Hashtable<ChessCell,ChessMovespec>hash,boolean from)
{
	for(int lim=all.size()-1; lim>=0; lim--)
	{
		ChessMovespec m = (ChessMovespec)all.elementAt(lim);
		switch(m.op)
		{
		default: break;
		case MOVE_DROPCAPTIVE:
		case MOVE_CASTLE:
		case MOVE_SUICIDE:
		case MOVE_BOARD_BOARD:
			if(from) { hash.put(getCell(m.source,m.from_col,m.from_row),m); }
			else { hash.put(getCell(m.dest,m.to_col,m.to_row),m); }
		}
		}
}
/**
 * getTargets() is called from the user interface to get a hashtable of 
 * cells which the mouse can legally hit.
 * 
 * Chess uses the move generator for most of the logic of where it's legal
 * for the mouse to pick up or drop something.  We start with the list of legal
 * moves, and select either the legal "from" spaces, or the legal "to" spaces.
 * 
 * The advantage of this approach is that the logic for "legal moves" whatever it
 * may be, is needed anyway to drive the robot, and by reusing the move list we
 * avoid having to duplicate that logic.
 * 
 * @return
 */
public Hashtable<ChessCell,ChessMovespec>getTargets()
{
	Hashtable<ChessCell,ChessMovespec>hash = new Hashtable<ChessCell,ChessMovespec>();
	CommonMoveStack all = new CommonMoveStack();

		switch(board_state)
		{
		default: break;
		case Check:
		case Play:
		case Filter:
			{	offerDraw = true;
			    addMoves(all,whoseTurn);
				filterCheckMoves(all,whoseTurn);
				loadHash(all,hash,pickedObject==null);
			}
			break;
		}
	return(hash);
}

private void filterCheckMovesInternal(CommonMoveStack all,int who,ChessBoard from)
{	
	//long dig = Digest();
	for(int lim=all.size()-1; lim>=0; lim--)
	{
		ChessMovespec m = (ChessMovespec)all.elementAt(lim);
		RobotExecute(m,false);
		if(attackingKing(who))
		{	all.remove(lim,false);
		}
		UnExecute(m);
		sameboard(from);
		//long newdig = Digest();
		//if(newdig!=dig)
		//{
		//sameboard(from);
		//G.Assert(newdig==dig,"digest changed");
		//}
	}
	//long newdig = Digest();
	//if(newdig!=dig)
	//{
	//sameboard(from);
	//G.Assert(newdig==dig,"digest changed");
	//}
}
public void filterCheckMoves(CommonMoveStack all,int who)
{
	ChessBoard cp = cloneBoard();
	cp.robotBoard = true;
	cp.unPickObject();
	cp.acceptPlacement();
	ChessBoard fr = cp.cloneBoard();
	fr.sameboard(cp);
	cp.filterCheckMovesInternal(all,who,fr);
}
private void filterStalemateMovesInternal(CommonMoveStack all,int who,ChessBoard from)
{	//long dig = Digest();
	for(int lim=all.size()-1; lim>=0; lim--)
	{
		ChessMovespec m = (ChessMovespec)all.elementAt(lim);
		RobotExecute(m,true);
		if(gameOverNow())
		{
			if(!winForPlayerNow(who))
				{ all.remove(lim, false); 
				}
		}
		UnExecute(m);
		//long newdig = Digest();
		//sameboard(from);
		//G.Assert(newdig==dig,"digest changed");
	}
}
public void filterStalemateMoves(CommonMoveStack all)
{	if(board_state==ChessState.Play)
	{
	ChessBoard cp = cloneBoard();
	cp.robotBoard = true;
	cp.unPickObject();
	cp.acceptPlacement();
	cp.filterStalemateMovesInternal(all,whoseTurn,this);
	}
}
public boolean hasSimpleMoves()
{
	return(addSimpleMoves(null,whoseTurn,1,1));
}
public boolean hasEscapeCheckMoves()
{	CommonMoveStack all = new CommonMoveStack();
	offerDraw = false;
	addMoves(all,whoseTurn);
	filterCheckMoves(all,whoseTurn); 
	return(all.size()>0);
}
private boolean addSuicideMove(CommonMoveStack all,ChessCell cell,int who)
{	if(all!=null)
	{
	all.push(new ChessMovespec(MOVE_SUICIDE,cell,captured[who],who));	// suicide move
	}
	return(true);
}
 // add normal Chess or Ultima moves
 // "all" can be null
 // return true if there are any.
 // this should ignore the complications of check and uncovered check.  In robot games,
 // a move the result in check will be evaluated as a loss.  In human games, a post
 // filter will remove the illegal gestures.
 //
 public boolean addSimpleMoves(CommonMoveStack all,int who,int offset,int skip)
 {	boolean some = false;
 	CellStack pieces = occupiedCells[who];
 	for(int lim=pieces.size()-1; lim>=0; lim--)
 	{	// note that we can't just skip, because the order of pieces in the stack is not stable
 		ChessCell cell = pieces.elementAt(lim);
 		if(cell.cellInThreadGroup(offset,skip))
 	{	
 		ChessChip top = cell.topChip();
 		if(isImmobilized(cell,top,who))
 		{ if(!top.isKing())
 			{ some |= addSuicideMove(all,cell,who);
 			}
 		}
 		else
 		{
 		some |= addSimpleMoves(all, cell,top.piece,who);
 		if(some && (all==null))  { return(true); }
 		}}
 	}
 	if(variation==Variation.CrazyHouse)
 	{
 		ChessCell cap = captured[who^1];
 		int pieceMap = 0;
 		for(int lim = cap.height()-offset; lim>=0; lim-=skip)
 		{
 		ChessChip chip = cap.chipAtIndex(lim);
 		if(chip.promoted && chip.piece!=ChessPiece.Pawn) 
 		{	// captured, promoted pieces are pawns again
 			chip = ChessChip.getChip(ChessPiece.Pawn,chip.color,false);
 		}
 		if(!chip.promoted)
 		{
 		ChessPiece piece = chip.piece;
 		int bit = 1<<piece.ordinal();
 		if((pieceMap&bit)==0)
 		{
 		pieceMap |= bit;
 		addSimpleDropMoves(all,MOVE_DROPCAPTIVE,cap,lim,piece,who);
 	
 		}}}
 	}
 	return(some);
 }
 private void addSimpleDropMoves(CommonMoveStack all,int op,ChessCell cap,int lim,ChessPiece piece,int who)
 {	
		for(int sz = emptyCells.size()-1; sz>=0; sz--)
			{
			ChessCell c = emptyCells.elementAt(sz);
			if(piece!=ChessPiece.Pawn || (c.row>1 && c.row<nrows))
			{
			//G.Assert(c.topChip()==null,"should be empty");
			all.push(new ChessMovespec(op,cap,lim,c,who));
			}}
 }
 
 private boolean addPawnCaptureMove(CommonMoveStack all,ChessCell from,int direction,int who)
 {
		ChessCell capleft = from.exitTo(direction);
		if(capleft!=null)
			{
			ChessChip top = capleft.topChip();
			if(((top!=null)&&(playerIndex(top)!=who)) || (canCaptureEnPass(from,capleft,who)!=null))
				{
				nonKingMoves++;
				if(all!=null) { all.push(new ChessMovespec(from,capleft,who)); }
				return(true);
				}
			}
		return(false);
 }
 private boolean addPawnForwardMove(CommonMoveStack all,ChessCell from, int direction,int who)
 {
	 ChessCell forward = from.exitTo(direction);	// forward can't be null because we promote
	 if(forward!=null && forward.topChip()==null)
			{
		 	nonKingMoves++;
			if(all==null) { return(true); }
			all.push(new ChessMovespec(from,forward,who));
			if((from.row==pawnStartingRow(who))
				|| (hordeSide(who) && (from.row==startingRow(who))))	// horde pawns on the first rank can also advance two
				{
				ChessCell forward2 = forward.exitTo(direction);
				if(forward2.topChip()==null)
				{
				nonKingMoves++;
				all.push(new ChessMovespec(from,forward2,who));
				}
				}
			return(true);
			}
		return(false);
 }
 private boolean addNoncapturingMoves(CommonMoveStack all, ChessCell from, int direction, int who)
 {	ChessCell to = from;
 	boolean some = false;
 	while( ((to=to.fastExitTo(direction))!=null)
 			&& (to.topChip()==null))
 	{	if(all==null) { return(true); }
 		nonKingMoves++;
 		all.push(new ChessMovespec(from,to,who)); 
 		some = true;
 	}
 	return(some);
 }
 private void sweepNoncapturingMoves(ChessCell from, int direction, int who)
 {	ChessCell to = from;
 	while( ((to=to.fastExitTo(direction))!=null)
 			&& (to.topChip()==null))
 	{	to.sweep_counter = sweep_counter;
 	}
 }
 private boolean addMoves(CommonMoveStack all, ChessCell from, int direction, int who)
 {	ChessCell to = from;
 	ChessChip top = null;
 	boolean some = false;
 	while( (top==null) && ((to=to.exitTo(direction))!=null))
 	{	top = to.topChip();
 		if((top==null) || (playerIndex(top) != who))
 		{
 			if(all==null) { return(true); }
 			nonKingMoves++;
 			all.push(new ChessMovespec(from,to,who)); 
 			some = true;
 		}
 	}
 	return(some);
 }
 

 private boolean addNoncapturingRookMoves(CommonMoveStack all, ChessCell from, int who)
 {	boolean some = false;
 	for(int direction : rookDirections)
 	{
	some |= addNoncapturingMoves(all,from, direction, who);
	if(some && (all==null)) break;
 	}
 	return(some);
 }
 private void sweepRookMoves(ChessCell from, int who)
 {	for(int direction : rookDirections)
 	{
	sweepNoncapturingMoves(from, direction, who);
 	}
 }
 private void sweepCustodialCapture(ChessCell from,int direction,int who)
 {
	 ChessCell side = from.exitTo(direction);
	 if(side!=null)
	 {
		 ChessChip top = side.topChip();
		 if((top!=null)&&(playerIndex(top)!=who))
		 {
			 ChessCell side2 = side.exitTo(direction);
			 if(side2!=null)
			 {
				 ChessChip top2 = side2.topChip();
				 if((top2!=null) && (playerIndex(top2)==who)) { side.sweep_counter = sweep_counter; }
			 }
			 
		 }
	 }
 }
 private void sweepCustodialPawnMoves(ChessCell from,int direction,int who)
 {
	 while( ((from=from.exitTo(direction))!=null)
			 && (from.topChip()==null))
	 {	sweepCustodialCapture(from,direction+CELL_QUARTER_TURN,who);
	 	sweepCustodialCapture(from,direction-CELL_QUARTER_TURN,who);
	 }
 }
 
 private void sweepCustodialPawnMoves(ChessCell from, int who)
 {	for(int direction : rookDirections)
 	{
	sweepCustodialPawnMoves(from, direction, who);
 	}
 }
 private boolean addMoves(CommonMoveStack all, ChessCell from, int[]directions, int who)
 {	boolean some = false;
 	for(int direction : directions)
 	{
	some |= addMoves(all,from, direction, who);
	if(some && (all==null)) break;
 	}
 	return(some);
 }

 private boolean addSingleMoves(CommonMoveStack all, ChessCell from, int[]directions, int who,boolean chamelion)
 {	boolean some = false;
 	for(int direction : directions)
 	{
 	ChessCell to = from.exitTo(direction);
 	if(to!=null)
 	{
 	ChessChip top = to.topChip();
 	if((chamelion ? ((top!=null) && top.isKing()) : true)
 		&& ((top==null) || (playerIndex(top)!=who)))
 	{
 		if(all==null) { return(true); }
 		some = true;
 		// move by a king
 		all.push(new ChessMovespec(from,to,who));
 	}}}
 	return(some);
 }
 
 private boolean addAtomicKingMoves(CommonMoveStack all, ChessCell from, int[]directions, int who)
 {	boolean some = false;
 	for(int direction : directions)
 	{
 	ChessCell to = from.exitTo(direction);
 	if(to!=null)
 	{
 	ChessChip top = to.topChip();
 	if(top==null)
 	{
 		// move by a king, can't be a capture
 		some = true;
 		if(all!=null) { all.push(new ChessMovespec(from,to,who)); }
 	}}}
 	return(some);
 }
 
 private void sweepSingleMoves(ChessCell from, int[]directions, int who,boolean chamelion)
 {	
 	for(int direction : directions)
 	{
 	ChessCell to = from.exitTo(direction);
 	if(to!=null)
 	{
 	if(chamelion)
	 	{
	 		ChessChip top = to.topChip();
	 		if((top!=null) && top.isKing() && (playerIndex(top)!=who))
	 		{
	 			to.sweep_counter = sweep_counter;
	 		}
	 	}
 	else
	 	{
	 	to.sweep_counter = sweep_counter;
	 	}
 	}
 	}
 }
 private boolean addRookMoves(CommonMoveStack all,ChessCell from,int who)
 {
	 return(addMoves(all,from,rookDirections,who));
 }

 private boolean addBishopMoves(CommonMoveStack all,ChessCell from,int who)
 {	return(addMoves(all,from,bishopDirections,who));
 }
 private void sweepBishopMoves(ChessCell from,int who)
 {	for(int dir : bishopDirections) { sweepNoncapturingMoves(from,dir,who); }
 }
 private boolean addQueenMoves(CommonMoveStack all,ChessCell from,int who)
 {	return(addMoves(all,from,queenDirections,who));
 }
 private void sweepQueenMoves(ChessCell from,int who)
 {	for(int dir : queenDirections) { sweepNoncapturingMoves(from,dir,who);}
 }
 private boolean addKingMoves(CommonMoveStack all,ChessCell from,int who,boolean chamelion)
 {	if(variation==Variation.Atomic) 
 		{
	 	return addAtomicKingMoves(all,from,queenDirections,who);
 		}
	 return(addSingleMoves(all,from,queenDirections,who,chamelion));
 }
 
 private void sweepKingMoves(ChessCell from,int who,boolean chamelion)
 {	sweepSingleMoves(from,queenDirections,who,chamelion);
 }
 
 private boolean add960CastlingMoves(CommonMoveStack all,ChessCell from,int who)
 {	boolean some = false;
	 if(!kingHasMoved[who] && (board_state!=ChessState.Check))
	 {	
	 	if(!kingRookHasMoved[who])	{	some |= add960CastlingMoves(all,from,who,OO_KING,OO_ROOK,CELL_RIGHT); }
	 	if(!queenRookHasMoved[who]) {	some |= add960CastlingMoves(all,from,who,OOO_KING,OOO_ROOK,CELL_LEFT); }
	 }
	 return some;
 }
 
 private boolean add960CastlingMoves(CommonMoveStack all,ChessCell king_src,int who,char king_col,char rook_col,int direction)
 {	
 	// find the rook
 	ChessCell rook_src = king_src;
 	ChessChip myRook = null;
 	ChessChip myKing = pickedObject!=null ? pickedObject : king_src.topChip();
 	do { rook_src = rook_src.exitTo(direction);
 		 if(rook_src!=null) { myRook= rook_src.topChip(); } 
 		}
 	while(rook_src!=null && (myRook==null || (myRook.piece!=ChessPiece.Rook) || (myRook.color!=myKing.color)));

 	ChessCell rook_dest = getCell(rook_col,king_src.row);
 	if((rook_dest!=rook_src)
 			&& (rook_dest!=king_src)
 			&& (rook_dest.topChip()!=null))
 		{ return false; }	// destination must be empty unless one of the involved pieces

 	if(rook_src==null) { return false; }	// rook captured
 	
 	// spaces between the king source and dest must be empty and not en prise
 	int other = 1^who;
 	boolean fail = false;
	
	if(king_src.col!=king_col)	// if the king doesn't move, it's all ok
 	{
	// this is where the king will really end up
	char king_dest_col = (rook_col>king_col) ? OOO_KING : OO_KING;
	int move_dir = king_src.col>king_dest_col ? CELL_LEFT : CELL_RIGHT;
 	ChessCell step = king_src.exitTo(move_dir);
 	boolean ended = false;
 	while(!fail && !ended && step!=null)
 	{	if(step!=rook_src)
 		{
 			fail |= step.topChip()!=null;
 		}
 		fail |= attackingSquare(step,other); 		
 		ended = step.col==king_dest_col;
 		step = step.exitTo(move_dir);
 	}}

	
 	if(!fail && (all!=null))
 	{	
 		all.push(new ChessMovespec(MOVE_CASTLE,king_src,rook_src,who));
 	}
 	return !fail;
 }

 private boolean addCastlingMoves(CommonMoveStack all,ChessCell from,int who)
 {
	 switch(variation)
	 {
	 case Chess960:	return add960CastlingMoves(all,from,who);
	 case Atomic:
	 case CrazyHouse:
	 case Horde:
	 case Chess: return(addStandardCastlingMoves(all,from,who));
	 default: throw G.Error("not expecting %s",variation);
	 }
 }
 private boolean addStandardCastlingMoves(CommonMoveStack all,ChessCell from,int who)
 {
	 // the king must not be in check right now.  board_state is not a reliable test, because
	 // it is Filter rather than Check while the game is deciding whether the position is checkmate.
	 if(!kingHasMoved[who] && !attackingKing(who))
	 {	ChessCell start = kingLocation[who];
	 	int other = 1^who;
		if(!kingRookHasMoved[who])
		{	
			int dir = CELL_RIGHT;
			ChessCell next = start.exitTo(dir);
			if(next.topChip()==null && !attackingSquare(next,other))
			{	ChessCell next2 = next.exitTo(dir);
				if((next2!=null) && (next2.topChip()==null) 
						&& !attackingSquare(next2,other)
						)
				{	ChessChip rook = next2.exitTo(dir).topChip();
					// hasMoved doesn't track captures, so we need to check
					// that the rook is still there.
					if((rook!=null)
							&& (rook.piece==ChessPiece.Rook)
							&& (playerIndex(rook)==who))
					{
					if(all==null) { return(true); }
					all.push(new ChessMovespec(start,next2,who));
					}
				}
			}
		}
		if(!queenRookHasMoved[who])
		{
			int dir = CELL_LEFT;
			ChessCell next = start.exitTo(dir);
			if((next.topChip()==null) && !attackingSquare(next,other))
			{	ChessCell next2 = next.exitTo(dir);
				if((next2.topChip()==null)&&!attackingSquare(next2,other))
				{	ChessCell next3 = next2.exitTo(dir);
					if(next3.topChip()==null)
					{
					ChessCell qr = next3.exitTo(dir);
					ChessChip rook = (qr!=null) ? qr.topChip() : null;
					// hasMoved doesn't track captures, so we need to check
					// that the rook is still there.
					if((rook!=null)
							&&(rook.piece==ChessPiece.Rook)
							&&(playerIndex(rook)==who))
					{
					if(all==null) { return(true); }
					all.push(new ChessMovespec(start,next2,who));
					}}
				}
			}
		
		}
	 }
	 return(false);
 }
 private boolean addKnightStepMoves(CommonMoveStack all,ChessCell from,ChessCell step, int direction,int who)
 {	if(step!=null)
 	{	ChessCell to = step.exitTo(direction);
 		if(to!=null)
 		{	ChessChip top = to.topChip();
 			if((top==null) || (playerIndex(top)!=who))
 			{
 				if(all!=null) { all.push(new ChessMovespec(from,to,who)); }
 				return(true);
 			}
 		}
 	}
 	return(false);
 }
 private void sweepKnightStepMoves(ChessCell from,ChessCell step, int direction,int who)
 {	if(step!=null)
 	{	ChessCell to = step.exitTo(direction);
 		if(to!=null)
 		{	to.sweep_counter = sweep_counter;
 		}
 	}
 }
 private boolean addKnightMoves(CommonMoveStack all,ChessCell from,int who)
 {	boolean some = false;
 	for(int direction : rookDirections)
 	{
 		ChessCell step = from.fastExitTo(direction);
 		if(step!=null)
 		{	some |= addKnightStepMoves(all,from,step,direction+1,who);
 			some |= addKnightStepMoves(all,from,step,direction-1,who);
 		}
 	}
 	return(some);
 }
 private void sweepKnightMoves(ChessCell from,int who)
 {	
 	for(int direction : rookDirections)
 	{
 		ChessCell step = from.fastExitTo(direction);
 		if(step!=null)
 		{	sweepKnightStepMoves(from,step,direction+1,who);
 			sweepKnightStepMoves(from,step,direction-1,who);
 		}
 	}
 }
 private boolean addNoncapturingMoves(CommonMoveStack all,ChessCell from,int who)
 {	boolean some = false;
 	for(int direction : queenDirections)
 	{	some |= addNoncapturingMoves(all,from,direction,who);
 		if(some && (all==null)) { return(true); } 
 	}
 	return(some);
 }
 private void sweepNoncapturingMoves(ChessCell from,int who)
 {	
 	for(int direction : queenDirections)
 	{	sweepNoncapturingMoves(from,direction,who);
 	}
 }
 // who is the color potentially being immobilized 
 private boolean isImmobilized(ChessCell from,ChessChip fromTop,int who)
 {	
	if(variation==Variation.Ultima)
	{
	boolean lockByChamelion = (fromTop.piece==ChessPiece.Immobilizer);
 	for(int direction : queenDirections)
 	{
	 ChessCell adj = from.exitTo(direction);
	 if(adj!=null)
	 {	ChessChip top = adj.topChip();
	 	if((top!=null)
	 			&& ((top.piece==ChessPiece.Immobilizer)
	 					|| ((top.piece==ChessPiece.Chamelion)
	 						&& (fromTop!=null)
	 						&& (fromTop.piece==ChessPiece.Immobilizer))
	 					|| (lockByChamelion && (top.piece==ChessPiece.Immobilizer))) 
	 			&& (playerIndex(top)!=who))
	 	{	return(true);
	 	}
	 }
 	}}
 	return(false);
 }
 
 // leap over zero, one or several enemy pieces.  If chamelion is true, only leap over long leapers.
 private boolean addLongLeaperMoves(CommonMoveStack all, ChessCell from, int direction, int who,boolean chamelion)
 {	ChessCell to = from;
 	boolean some = false;
 	while( (to=to.exitTo(direction))!=null)
 	{	ChessChip top = to.topChip();
 	    if(top==null)
 			{ if(chamelion ? some : true)
 				{if(all==null) { return(true); } 
 				 all.push(new ChessMovespec(from,to,who)); some = true;
 				}
 			}// another landing spot
 		else if(playerIndex(top)==who) { return(some); }					  // blocked by our piece
 		else if(!chamelion || (top.piece==ChessPiece.LongLeaper))
 		{	// found an enemy piece we can leap
 			ChessCell land = to.exitTo(direction);
 			if((land==null) || (land.topChip()!=null)) { return(some); }	// no place to land
 			if(all==null) { return(true); }
 			all.push(new ChessMovespec(from,land,who));	// valid landing space
 			to = land;
 			some = true;			
 		}
 	}
 	return(some);
 }
 // leap over zero, one or several enemy pieces.  If chamelion is true, only leap over long leapers.
 private void sweepLongLeaperMoves(ChessCell from, int direction, int who)
 {	ChessCell to = from;
 	ChessCell prev = null;
 	ChessChip ptop = null;
 	// mark places where if a piece were placed, a long leaper could leap
 	while( (to=to.exitTo(direction))!=null)
 	{	ChessChip top = to.topChip();
 		if(top!=null)
 		{
 			if(playerIndex(top)==who) { break; }	// our own piece
 		}
 		else
 		if( (prev!=null) && (ptop==null))
 		{
 			prev.sweep_counter = sweep_counter;
 		}
 		ptop = top;
 		prev = to;
 	}
 }
 private boolean addLongLeaperMoves(CommonMoveStack all,ChessCell from,int who,boolean chamelion)
 {	boolean some = false;
 	for(int direction : queenDirections)
 	{	some |= addLongLeaperMoves(all,from,direction,who,chamelion);
 		if(some && (all==null)) { return(true); } 
 	}
 	return(some);
 }
 
 private void sweepLongLeaperMoves(ChessCell from,int who)
 {	
 	for(int direction : queenDirections)
 	{	sweepLongLeaperMoves(from,direction,who);
 	}
 }
 
 
 // add normal chess moves from a particular cell
 // "all" can be null
 // return true if there are any.
 public boolean addSimpleMoves(CommonMoveStack all,ChessCell from,ChessPiece moving,int who)
 {	boolean some = false;
 	if(from.onBoard)
 	{
 	switch(moving)
 	{
	case Pawn:
		{
		int direction = forwardDirection(who);
		some |= addPawnForwardMove(all,from,direction,who);
		some |= addPawnCaptureMove(all,from,direction-1,who);
		some |= addPawnCaptureMove(all,from,direction+1,who);
		break;
		}
	case Rook:
		some |= addRookMoves(all, from, who);
		break;
	case Bishop:
		some |= addBishopMoves(all,from, who);
		break;
	case Queen: 
		some |= addQueenMoves(all,from,who);
		break;
	case King:
		some |= addKingMoves(all,from,who,false);
		some |= addCastlingMoves(all,from,who);
		break;
	case Knight:
		some |= addKnightMoves(all,from,who);
		break;
	//
	// ultima pieces
	//
	case CustodialPawn:
		some |= addNoncapturingRookMoves(all,from,who);
		break;
	case UltimaKing:
		some |= addKingMoves(all,from,who,false);
		break;
	case Withdrawer:
	case Immobilizer:
	case Coordinator:
		some |= addNoncapturingMoves(all,from,who);
		break;
	case Chamelion:
		some |= addNoncapturingMoves(all,from,who);
		some |= addLongLeaperMoves(all,from,who,true);
		some |= addKingMoves(all,from,who,true);
		break;
	case LongLeaper:
		some |= addLongLeaperMoves(all,from,who,false);
		break;
	default: G.Error("Not expecting %s",moving);
 	}}
 	else
 	{	// from the rack, Crazy house
  		addSimpleDropMoves(all,MOVE_DROPCAPTIVE,from,pickedIndex,moving,who);
 	}
	 return(some);
 }
 
 public boolean reachesKing(ChessCell from,ChessCell king,int direction)
 {	while( (from=from.exitTo(direction))!=null)
 	{ 	if(from==king) { return(true); }
 		if(from.topChip()!=null) { return(false); }	// reaches something else
 	}
 	return(false);
 }
 public boolean leapsKing(ChessCell from,ChessCell king,int direction,int who)
 {	while( (from=from.exitTo(direction))!=null)
 	{ 	if(from==king) 
 			{ 	// needs a landing spot
 				from=from.exitTo(direction);
 				return((from!=null)&&(from.topChip()==null));
 			}
 		ChessChip top = from.topChip();
 		if(top!=null)
 		{
 		if(playerIndex(top)==who) { return(false); }
 		from=from.exitTo(direction);
 		if((from==null)||(from.topChip()!=null)) { return(false); }
 		}
 	}
 	return(false);
 }
 private boolean exitPinch(ChessCell from, int direction,int who)
 {
	 ChessCell adj = from.exitTo(direction);
	 if(adj!=null)
	 {
		 ChessChip top = adj.topChip();
		 return((top!=null)&&(playerIndex(top)==who));
	 }
	 return(false);
 }
 private boolean moveToReach(ChessCell from, int direction,char col,int row)
 {	while(( (from = from.exitTo(direction))!=null)
		  && (from.topChip()==null))
 		{	if((col==from.col)&&(row==from.row)) 
 				{ return(true); }
 		}
 		return(false);
 }
 private boolean moveToReachTarget(ChessCell from, int direction,char col,int row)
 {	while(( (from = from.exitTo(direction))!=null)
		  && !((col==from.col)&&(row==from.row)))
 		{	if((from.topChip())!=null) { return(false);}
 		}
 		return(from!=null);
 } 
 public boolean attackingSquare(ChessCell target,ChessCell from,ChessPiece type,int bywho)
 {	 if(target!=null)
	 {
	 if(variation==Variation.Atomic)
	 {
		 ChessCell king = kingLocation[bywho];
		 if((king!=null)
				 && (Math.abs((target.col-king.col))<=1)
				 && (Math.abs((target.row-king.row))<=1))
		 {	// in atomic chess, you can't attack any piece that's adjacent to your own king
			 return false;
		 }
	 }
	 switch(type)
	 {
	 default: break;
	 case Withdrawer:
	 	{
	 		if((Math.abs(from.col-target.col)<=1)
	 				&& (Math.abs(from.row-target.row)<=1))
	 		{	int direction = findDirection(target.col,target.row,from.col,from.row);
	 			ChessCell adj = from.exitTo(direction);
	 			return((adj!=null) && (adj.topChip()==null));
	 		}
	 	}
	 	break;
	 case Chamelion:
	 	{
	 		ChessChip top = target.topChip();
	 		if(top!=null && top.isKing())
	 		{
	 			for(int direction:queenDirections) 
	 				{ if(from.exitTo(direction)==target) 
	 					{ return(true); 
	 					}
	 				}
	 		}
	 	}
	 	break;
	 case Pawn:
	 	{
	 		int direction = forwardDirection(bywho);
	 		return( (from.exitTo(direction+1)==target) || (from.exitTo(direction-1)==target));
	 	}
	 	
	 case Rook:
		 if(from.col==target.col) { return(reachesKing(from,target,target.row>from.row?CELL_UP:CELL_DOWN)); }
		 else if(from.row==target.row) { return(reachesKing(from,target,target.col>from.col ? CELL_RIGHT : CELL_LEFT)); }
		 break;
	 	
	 case Bishop:
		 if(from.col<target.col) { return(reachesKing(from,target,target.row>from.row ? CELL_UP_RIGHT : CELL_DOWN_RIGHT)); }
		 else if(from.col>target.col) { return(reachesKing(from,target,target.row>from.row ? CELL_UP_LEFT : CELL_DOWN_LEFT)); }
		 break;
	 	
	 case Queen:
		 return(attackingSquare(target,from,ChessPiece.Rook,bywho) || attackingSquare(target,from,ChessPiece.Bishop,bywho));
	 	
	 case King: 
	 case UltimaKing:	// ultima kings can close the gap if the other king isn't immobilized
		 for(int direction:queenDirections) { if(from.exitTo(direction)==target) { return(true); }}
		 break;
	  
	 case Knight:
		 for(int direction : rookDirections)
		 {	ChessCell step = from.exitTo(direction);
		 	if(step!=null)
		 	{	if(step.exitTo(direction+1)==target) { return(true); }
		 		if(step.exitTo(direction-1)==target) { return(true); }
		 	}}
		 break;
		 
	 case LongLeaper:
	 	{
		 if(from.col==target.col) { return(leapsKing(from,target,target.row>from.row?CELL_UP:CELL_DOWN,bywho)); }
		 else if(from.row==target.row) { return(leapsKing(from,target,target.col>from.col ? CELL_RIGHT : CELL_LEFT,bywho)); }
		 
		 if(from.col<target.col) { return(leapsKing(from,target,target.row>from.row ? CELL_UP_RIGHT : CELL_DOWN_RIGHT,bywho)); }
		 else if(from.col>target.col) { return(leapsKing(from,target,target.row>from.row ? CELL_UP_LEFT : CELL_DOWN_LEFT,bywho)); }
		 }
		 break;
	 case CustodialPawn:
		 if(from.row!=target.row)	// possible horizontal
		 {	int colDif = from.col-target.col;
		 	if(colDif==0)
		 	{	// same column
				 int direction = findDirection(from.col,from.row,from.col,target.row);
				 return(exitPinch(target,direction,bywho)
						 && moveToReachTarget(from,direction,from.col,target.row));
		 	}
		 	else if(Math.abs(colDif)==1)
		 	{	// adjacent column
			 int direction = findDirection(from.col,from.row,from.col,target.row);
			 int pinchDirection = findDirection(from.col,target.row,target.col,target.row);
			 return(exitPinch(target,pinchDirection,bywho)
					 && moveToReach(from,direction,from.col,target.row));
		 	}
		 }
		 if(from.col!=target.col)	// possible vertical
		 {	int rowDif = from.row-target.row;
		 	if(rowDif==0)
		 	{	// same row
				 int direction = findDirection(from.col,from.row,target.col,from.row);
				 return(exitPinch(target,direction,bywho)
						 && moveToReachTarget(from,direction,target.col,from.row));
		 	}
		 	else if(Math.abs(rowDif)==1)
		 	{	// adjacent row
			 int direction = findDirection(from.col,from.row,target.col,from.row);
			 int pinchDirection = findDirection(target.col,from.row,target.col,target.row);
			 return(exitPinch(target,pinchDirection,bywho)
					 && moveToReach(from,direction,target.col,from.row));
		 	}
		 }
		 break;
	 case Coordinator:
	 	{
		ChessCell my = kingLocation[bywho];
		if(my!=null)
		{
			if(target.col==my.col)
			{	// kings in same column
				if((from.row==target.row)&&(from.col!=my.col)) 
					{ return(true); }	// already there
				
				int primeDirection = findDirection(from.col,from.row,from.col,target.row);
				// primeDirection moves orthogonally to the capture column
				// +- 1 move diagonally to the capture column
				for(int direction=primeDirection-1; direction<=primeDirection+1; direction++)
				{
				ChessCell d = from;
				ChessChip top = null;
				while(((d=d.exitTo(direction))!=null)
						&& ((top=d.topChip())==null)
						&& (d.row!=target.row) )
					{					
					}
				if((top==null) && (d!=null) && (d.row==target.row))
					{ return(true); }
				}
				return(false);
			}
			else if(target.row==my.row)
			{	// kings in same row
				if((from.col==target.col)&&(from.row!=my.row))
					{ return(true); }	// already there
				int primeDirection = findDirection(from.col,from.row,target.col,from.row);
				for(int direction = primeDirection-1; direction<=primeDirection+1; direction++)
				{
				ChessCell d = from;
				ChessChip top = null;
				while(((d=d.exitTo(direction))!=null) 
						&& ((top=d.topChip())==null)
						&& (d.col!=target.col) )
					{					
					}
				if((top==null) && (d!=null) && (d.col==target.col)) 
					{ return(true); }
				}
				return(false);
			}
			}
		}
	 }}
	 return(false);
 }

 private boolean attackingKing(int who)
 {	if(kingLocation[who]==null) { return !hordeSide(who); }	// already gone (atomic attack), but the horde never had a king
 	int next = 1^who;
 	ChessCell loc = kingLocation[who];
 	boolean direct = attackingSquare(loc,next);
 	if(!direct)
 	{
 	switch(variation)
 	{
 	default: break;
 	case Atomic:
 		ChessId hisColor = playerColor[who];
 		for(int dir = loc.geometry.n-1; dir>=0; dir--)
 		{
 			ChessCell adj = loc.exitTo(dir);
 			
 			if(adj!=null)
 			{
 				ChessChip top = adj.topChip();
 				if(top!=null && top.color==hisColor)
 				{
 					if(attackingSquare(adj,next)) { return true; }
 				}
 			}
 		}
 		break;
 	}}
 	return(direct);
 }
 private boolean attackingSquare(ChessCell dest,int byWho)
 {
 	CellStack pieces = occupiedCells[byWho];
 	for(int lim=pieces.size()-1; lim>=0; lim--)
 	{	ChessCell c = pieces.elementAt(lim);
 		ChessChip top = c.topChip();
 		if(!isImmobilized(c,top,byWho))
 		{	if(attackingSquare(dest,c,top.piece,byWho)) 
 				{ return(true); }
 		}
 	}
 	return(false);
 }
 int sweep_counter=0;
 
 // add normal chess moves from a particular cell
 // "all" can be null
 // return true if there are any.
 public void sweepCoverage(ChessCell from,int who)
 {	
 	from.sweep_counter = sweep_counter;
 	ChessChip moving = from.topChip();
 	switch(moving.piece)
 	{
	case Pawn:
		{
		int direction = forwardDirection(who);
		ChessCell n1 = from.exitTo(direction+1);
		if(n1!=null) { n1.sweep_counter=sweep_counter; }
		ChessCell n2 = from.exitTo(direction-1);
		if(n2!=null) { n2.sweep_counter = sweep_counter; }
		}
		break;
	case Rook:
		sweepRookMoves(from, who);
		break;
	case Bishop:
		sweepBishopMoves(from, who);
		break;
	case Queen: 
		sweepQueenMoves(from,who);
		break;
	case King:
		sweepKingMoves(from,who,false);
		break;
	case Knight:
		sweepKnightMoves(from,who);
		break;
	//
	// ultima pieces
	//
	case CustodialPawn:
		sweepCustodialPawnMoves(from,who);
		break;
	case UltimaKing:
		sweepKingMoves(from,who,false);
		break;
	case Withdrawer:
	case Immobilizer:
	case Coordinator:
		sweepNoncapturingMoves(from,who);
		break;
	case Chamelion:
		sweepKingMoves(from,who,true);
		break;
	case LongLeaper:
		sweepLongLeaperMoves(from,who);
		break;
	default: G.Error("Not expecting %s",moving);
 	}
 }
 // mark cells that the opposing king can't occupy.
 // Who is the attacking player.
 public void sweepCoverage(int who)
 {	sweep_counter++;
 	switch(variation)
	 {
	 default: throw G.Error("Not expecting %s",variation); 
	 case Ultima:
	 case Chess960:
	 case Atomic:
	 case CrazyHouse:
	 case Horde:
	 case Chess:
 		 // captures are mandatory
		 CellStack cells =  occupiedCells[who];
		 for(int lim = cells.size()-1; lim>=0; lim--)
		 {
			 sweepCoverage(cells.elementAt(lim),who);
		 }
		 break;
	 }
 }
 int sweepKingRange(ChessCell from,int bound)
 {	int count = 0;
 	from.sweep_counter = sweep_counter;
 	for(int direction = from.geometry.n-1; direction>=0; direction--)
 	{
	ChessCell ex = from.exitTo(direction);
	if((ex!=null) && (ex.sweep_counter<bound) && (ex.topChip()==null))
		{
		count++;
		ex.sweep_counter=sweep_counter;
		count += sweepKingRange(ex,bound);
		}
 	}
 	return(count);
 }
 int sweepKingRange(int who)
 {	sweepCoverage(1^who);
 	int boundary = sweep_counter;
 	sweep_counter++;
 	ChessCell loc = kingLocation[who];
 	int range = (loc==null)?0:sweepKingRange(loc,boundary);
 	return(range);
 }
 public boolean addMoves(CommonMoveStack all,int who)
 {
	 return addMoves(all,who,1,1);
 }
 public boolean addMoves(CommonMoveStack all,int who,int offset,int skip)
 {	boolean some = false;
 	switch(variation)
	 {
	 default: throw G.Error("Not expecting %s",variation); 
	 case Ultima:
	 case Chess960:
	 case Atomic:
	 case CrazyHouse:
	 case Horde:
	 case Chess:
 		 switch(board_state)
 		 {
 		 default: throw G.Error("Not expecting state %s",board_state);
 		 case AcceptOrDecline:
 			 if(offset==1)
 			 {
 			 if(drawIsLikely()) { all.push(new ChessMovespec(MOVE_ACCEPT_DRAW,whoseTurn)); }
 			 all.push(new ChessMovespec(MOVE_DECLINE_DRAW,whoseTurn));
 			 }
 			 break;
 		 case Check:
 		 case Play:
 		 case Filter:
 			 if(pickedObject==null)
 			 {
 			 some = addSimpleMoves(all,whoseTurn,offset,skip); 
 			 }
 			 else if(offset==1)
 			 {	// something is already moving
 			 ChessCell source = getSource();
 			 ChessPiece piece = pickedObject.piece;
 			 switch(source.rackLocation())
 			 {
 			 case Black_Captured:
 			 case White_Captured:
 				some = addSimpleMoves(all,source,piece,who); 
 				break;
 			 default:
 				if(isImmobilized(source,pickedObject,who))
 	 			 {
 	 			 some = addSuicideMove(all,source,who);
 	 			 }
 	 			 else
 	 			 {
 	 			 some = addSimpleMoves(all,source,piece,who); 
 	 			 }
 				break;
 			 }
 			 }
 			if( offerDraw 
 					&& offset==1
 					&& canOfferDraw()
 					&& ((moveNumber-lastProgressMove)>8))
 			 {
 				 all.push(new ChessMovespec(MOVE_OFFER_DRAW,whoseTurn));
 			 }
 			 break;

 		 }
	 }
 	return(some);
 }
 private int nonKingMoves = 0;
 boolean offerDraw = false;
 
 CommonMoveStack  GetListOfMoves(boolean offer)
 {	CommonMoveStack all = new CommonMoveStack();
 	offerDraw = offer;
 	return getMoveList(all,1,1);
 }
 
 public CommonMoveStack getMoveList(CommonMoveStack all,int offset,int skip)
 {
  	addMoves(all,whoseTurn,offset,skip);
  	// special logic to poision stalemates.  If we have only king
  	// moves, filter them for check moves, and if nothing is left
  	// emit a special "claimvictory" move.  This will cause the 
  	// higher levels of the search to avoid this branch.  If it
  	// actually is impossible to avoid, it will be a stalemate.
  	if((board_state==ChessState.Play) 
  			&& (nonKingMoves==0)
  			&& (!attackingKing(whoseTurn))
  			)
  	{
  		filterCheckMoves(all,whoseTurn);
  		if(all.size()==0)
  		{
  			// nothing left
  			all.addElement(new ChessMovespec(MOVE_STALEMATE,whoseTurn));
  			
  		}
  	}
 	return(all);
 }
public boolean drawIsPossible() { return true; }
public boolean canOfferDraw() {
	return (movingObjectIndex()<0)
			&& ((board_state==ChessState.Play) || (board_state==ChessState.DrawPending))
			&& (moveNumber-lastDrawMove>4);
}
 
 

}
