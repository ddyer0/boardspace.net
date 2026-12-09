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
package ygame;

import static ygame.Ymovespec.*;



import com.codename1.ui.geom.Rectangle;

import bridge.Color;
import bridge.FontMetrics;

import lib.*;
import lib.Random;
import online.game.*;

/**
 * Y knows all about the game of Y, which is played
 * on an unusual board. 
 * 
 *  The principle interface with the game viewer is the "Execute" method
 *  which processes moves. 
 *  
 *  In general, the state of the game is represented by the contents of the board,
 *  whose turn it is, and an explicit state variable.  All the transitions specified
 *  by moves are mediated by the state.  In general, my philosophy is to be extremely
 *  restrictive about what to allow in each state, and have a lot of tripwires to
 *  catch unexpected transitions.   We expect to be fed only legal moves, but mistakes
 *  will be made and it's good to have the maximum opportunity to catch the unexpected.
 *  
 * Note that none of this class shows through to the game controller.  It's purely
 * a private entity used by the viewer and the robot.
 * 
 * @author ddyer
 *
 */

class YBoard extends RBoard<YCell> implements BoardProtocol,YConstants
{
	// repetition of positions can't happen in this game, so there are no draws by repetition
	public boolean drawLess() { return(true); }

	static int REVISION = 100;			// 100 represents the initial version of the game
	
	enum Edges 
	{ Left(1),Right(2),Down(4);
		int bit = 0;
		Edges(int bi) { bit = bi; }
		static int All = 7;
	}
	
	int sweep_counter = 0;
	public int getMaxRevisionLevel() { return(REVISION); }
	YVariation variation = YVariation.Y;
	private YState board_state = YState.Puzzle;	
	private YState unresign = null;	// remembers the orignal state when "resign" is hit
	private StateStack robotState = new StateStack();
	public YState getState() { return(board_state); }
	YCell board[][] = null;
    /**
     * this is the preferred method when using the modern "enum" style of game state
     * @param st
     */
	public void setState(YState st) 
	{ 	unresign = (st==YState.Resign)?board_state:null;
		board_state = st;
		if(!board_state.GameOver()) 
			{ AR.setValue(win,false); 	// make sure "win" is cleared
			}
	}

    private YId playerColor[]={YId.White_Chip_Pool,YId.Black_Chip_Pool};    
    private YChip playerChip[]={YChip.White,YChip.Black};
    private int playerIndex(YChip ch) { return 	(ch==playerChip[0]) ? 0 : 1;}
    private YCell playerCell[]=new YCell[2];
    // get the chip pool and chip associated with a player.  these are not 
    // constants because of the swap rule.
	public YChip getPlayerChip(int p) { return(playerChip[p]); }
	public YId getPlayerColor(int p) { return(playerColor[p]); }
	public YCell getPlayerCell(int p) { return(playerCell[p]); }
	public YChip getCurrentPlayerChip() { return(playerChip[whoseTurn]); }

	CellStack animationStack = new CellStack();
    private int chips_on_board = 0;			// number of chips currently on the board

    private boolean swapped = false;
    // intermediate states in the process of an unconfirmed move should
    // be represented explicitly, so unwinding is easy and reliable.
    public YChip pickedObject = null;
    public YChip lastPicked = null;
    private YCell blackChipPool = null;	// dummy source for the chip pools
    private YCell whiteChipPool = null;
    private CellStack pickedSourceStack = new CellStack(); 
    private CellStack droppedDestStack = new CellStack();
    private StateStack stateStack = new StateStack();
    

    private CellStack emptyCells=new CellStack();
    private CellStack occupiedCells[] = {new CellStack(), new CellStack()};
    private YState resetState = YState.Puzzle; 
    public YChip lastDroppedObject = null;	// for image adjustment logic

	// factory method to generate a board cell
	public YCell newcell(char c,int r)
	{	return(new YCell(this,YId.BoardLocation,c,r));
	}
	// constructor 
    public YBoard(String init,int players,long key,int map[],int rev) // default constructor
    {
        drawing_style = DrawingStyle.STYLE_NOTHING; // don't draw the cells.  STYLE_CELL to draw them
        Grid_Style = YGRIDSTYLE;
        setColorMap(map, players);
		initBoard(YnInCol,YNeighbors,YCoords ,YPerm );
        doInit(init,key,players,rev); // do the initialization 
        //autoReverseY();		// reverse_y based on the color map
    }
    
    public String gameType() { return(gametype+" "+players_in_game+" "+randomKey+" "+revision); }
    

    public void doInit(String gtype,long key)
    {
    	Tokenizer tok = new Tokenizer(gtype);
    	String typ = tok.nextToken();
    	int np = tok.hasMoreTokens() ? tok.intToken() : players_in_game;
    	long ran = tok.hasMoreTokens() ? tok.longToken() : key;
    	int rev = tok.hasMoreTokens() ? tok.intToken() : revision;
    	doInit(typ,ran,np,rev);
    }

    private void initBoard(int []nInCol,int[][]neighbors,double [][]coords,int perm[])
    {	// cellnumbers will correspond to the hexwiki page
    	// rows and columns start with a-1 and the lower left
    	// with i 1-5 straight down at the center.
    	// neighbors are and locations are as specified in hexwiki
    	// perm is an ad-hoc mapping to take our col,row to the cellnumber in hexwiki
    	board = new YCell[nInCol.length][0];
    	int idx = 0;
    	allCells = null;
    	forgetCellArray();
    	YCell cellArray[] = new YCell[coords.length];
    	for(int i=0;i<nInCol.length;i++) 
    		{ int nr = nInCol[i];
    		  YCell row[] = board[i]= new YCell[nr];
    		  for(int j=0;j<nr;j++)
    		  {	// this numbering scheme gives a-i across the bottom
    			// with row 1 at the bottom, row 2 above it and so on
    			  YCell c = row[j] = newcell((char)('A'+j),i+1);
    			  fullBoardSize++;
    			  c.next = allCells;
    			  c.cellNumber = perm[idx];
    	     	  c.xloc = coords[idx][0];
    			  c.yloc = coords[idx][1];
    			  allCells = c;
     			  cellArray[idx++] = c;
    		  }
    		}
    	// note that the connectivity array depends on this particular order
    	// of the cells in the cellarray, so we build it ourselves rather
    	// than whatever the default build process does.
    	setHiddenCellArray(cellArray);
    	
    	G.Assert(idx==coords.length,"Coords length mismatch");
    	G.Assert(idx==neighbors.length,"Neighbors length mismatch");
    	G.Assert(perm==null || idx==perm.length,"Perm length mismatch");
     	for(int i=0;i<idx;i++)
    	{	
    		YCell from = cellArray[i];
 	  		int nSpec[] = neighbors[i];
	   		for(int connectTo : nSpec)
    		{	from.addLink(cellArray[connectTo]);
    		}
    	}
     	// mark the edge properties of the cells
     	for(YCell c : board[0]) { c.setEdgeMask(Edges.Left.bit); } 
     	YCell last[] = board[board.length-1];
     	for(YCell c[] : board) 
     		{ c[0].setEdgeMask(Edges.Right.bit|c[0].edgeMask());
     		  if(c==last) { c[0].setEdgeMask(c[0].edgeMask()|Edges.Down.bit); }
     		  	else { c[c.length-1].setEdgeMask(c[c.length-1].edgeMask()|Edges.Down.bit);}
     		}
     }
    /* initialize a board back to initial empty state */
    public void doInit(String gtype,long key,int players,int rev)
    {	randomKey = key;
    	adjustRevision(rev);
    	players_in_game = players;
    	win = new boolean[players];
 		Random r = new Random(734687);	// this random is used to assign hash values to cells, common to all games of this type.
		setState(YState.Puzzle);
		variation = YVariation.findVariation(gtype);
		G.Assert(variation!=null,WrongInitError,gtype);
		robotState.clear();
		gametype = gtype;
		switch(variation)
		{
		default: throw G.Error("Not expecting variation %s",variation);
		case Y:
		}

		allCells.setDigestChain(r);		// set the randomv for all cells on the board
 		
	    
	    blackChipPool = new YCell(this,r,YId.Black_Chip_Pool);
	    blackChipPool.addChip(YChip.Black);
	    whiteChipPool = new YCell(this,r,YId.White_Chip_Pool);
	    whiteChipPool.addChip(YChip.White);
	    	    
	    whoseTurn = FIRST_PLAYER_INDEX;
	    chips_on_board = 0;
	    droppedDestStack.clear();
	    pickedSourceStack.clear();
	    stateStack.clear();
	    
	    pickedObject = null;
	    resetState = null;
	    lastDroppedObject = null;
	    int map[]=getColorMap();
	    // black moves first
	    playerCell[FIRST_PLAYER_INDEX] = blackChipPool; 
	    playerCell[SECOND_PLAYER_INDEX] = whiteChipPool; 
		playerColor[map[1]]=YId.White_Chip_Pool;
		playerColor[map[0]]=YId.Black_Chip_Pool;
		playerChip[map[1]]=YChip.White;
		playerChip[map[0]]=YChip.Black;
	    // set the initial contents of the board to all empty cells
		occupiedCells[0].clear();
		occupiedCells[1].clear();

		emptyCells.setSize(fullBoardSize);
		int i=0;
		for(YCell c = allCells; c!=null; c=c.next) { c.reInit(); emptyCells.QRSet(c,i++); }
		
        animationStack.clear();
        swapped = false;
        moveNumber = 1;

        // note that firstPlayer is NOT initialized here
    }


    /** create a copy of this board */
    public YBoard cloneBoard() 
	{ YBoard dup = new YBoard(gametype,players_in_game,randomKey,getColorMap(),revision); 
	  dup.copyFrom(this);
	  return(dup); 
   	}
    public void copyFrom(BoardProtocol b) { copyFrom((YBoard)b); }

    /* make a copy of a board.  This is used by the robot to get a copy
     * of the board for it to manipulate and analyze without affecting 
     * the board that is being displayed.
     *  */
    public void copyFrom(YBoard from_b)
    {
        super.copyFrom(from_b);
        chips_on_board = from_b.chips_on_board;
        robotState.copyFrom(from_b.robotState);
        getCell(emptyCells,from_b.emptyCells);
        getCell(occupiedCells,from_b.occupiedCells);
        unresign = from_b.unresign;
        board_state = from_b.board_state;
        getCell(droppedDestStack,from_b.droppedDestStack);
        getCell(pickedSourceStack,from_b.pickedSourceStack);
        stateStack.copyFrom(from_b.stateStack);
        pickedObject = from_b.pickedObject;
        resetState = from_b.resetState;
        lastPicked = null;

        getCell(playerCell,from_b.playerCell);
        AR.copy(playerColor,from_b.playerColor);
        AR.copy(playerChip,from_b.playerChip);
 
        if(robot==null && G.debug()) { sameboard(from_b); }
    }

    

    public void sameboard(BoardProtocol f) { sameboard((YBoard)f); }

    /**
     * Robots use this to verify a copy of a board.  If the copy method is
     * implemented correctly, there should never be a problem.  This is mainly
     * a bug trap to see if BOTH the copy and sameboard methods agree.
     * @param from_b
     */
    public void sameboard(YBoard from_b)
    {
        super.sameboard(from_b); // // calls sameCell for each cell, also for inherited class variables.
        G.Assert(unresign==from_b.unresign,"unresign mismatch");
        G.Assert(variation==from_b.variation,"variation matches");
        G.Assert(AR.sameArrayContents(playerColor,from_b.playerColor),"playerColor mismatch");
        G.Assert(AR.sameArrayContents(playerChip,from_b.playerChip),"playerChip mismatch");
        G.Assert(pickedObject==from_b.pickedObject, "picked Object mismatch");
        G.Assert(chips_on_board == from_b.chips_on_board,"chips_on_board mismatch");
        G.Assert(sameCells(pickedSourceStack,from_b.pickedSourceStack),"pickedsourceStack mismatch");
        G.Assert(sameCells(droppedDestStack,from_b.droppedDestStack),"droppedDestStack mismatch");

        // this is a good overall check that all the copy/check/digest methods
        // are in sync, although if this does fail you'll no doubt be at a loss
        // to explain why.
        checkDigestSame(from_b);

    }

    /** 
     * Digest produces a 64 bit hash of the game state.  This is used in many different
     * ways to identify "same" board states.  Some are relevant to the ordinary operation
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
        // the basic digestion technique is to xor a bunch of random numbers. 
    	// many object have an associated unique random number, including "chip" and "cell"
    	// derivatives.  If the same object is digested more than once (ie; once as a chip
    	// in play, and once as the chip currently "picked up", then it must be given a
    	// different identity for the second use.
        //
        Random r = new Random(64 * 1000); // init the random number generator
        long v = super.Digest(r);
		// many games will want to digest pickedSource too
		// v ^= cell.Digest(r,pickedSource);
		v ^= chip.Digest(r,playerChip[0]);	// this accounts for the "swap" button
		v ^= chip.Digest(r,pickedObject);
		v ^= Digest(r,pickedSourceStack);
		v ^= Digest(r,droppedDestStack);
		v ^= Digest(r,revision);
		v ^= r.nextLong()*(board_state.ordinal()*10+whoseTurn);
        return (v);
    }



    //
    // change whose turn it is, increment the current move number
    //
    public void setNextPlayer(replayMode replay)
    {
        switch (board_state)
        {
        default:
        	throw G.Error("Move not complete, can't change the current player");
        case Puzzle:
            break;
        case Play:
        case PlayOrSwap:
        	// some damaged games have 2 dones in a row
        	if(replay==replayMode.Live) { throw G.Error("Move not complete, can't change the current player"); }
			//$FALL-THROUGH$
		case ConfirmSwap:
        case Confirm:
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
    {	return(board_state.doneState());
    }
    // this is the default, so we don't need it explicitly here.
    // but games with complex "rearrange" states might want to be
    // more selective.  This determines if the current board digest is added
    // to the repetition detection machinery.
    public boolean DigestState()
    {	
    	return(board_state.digestState());
    }



    public boolean gameOverNow() { return(board_state.GameOver()); }
    
    public boolean sweepWin(int player)
    {
    	sweep_counter++;
    	int cc = edgeContactCount(player);
    	if(cc==3)
    	{
    		win[player]=true;
    		return(true);
    	}
    	return(false);
    }
    
    public int contactCount[] = { 0, 1, 1, 2, 1, 2, 2, 3};	// index by the mask which is a bitmask
    //
    // return 0-3, the count of the number of edges this player contacts
    // with their best group.  This is the ineffecient but sure method
    //
    public int edgeContactCount(int player)
    {	int best = 0;
    	CellStack occupied = occupiedCells[player];
    	for(int lim=occupied.size()-1; lim>=0; lim--)
    	{
    		YCell seed = occupied.elementAt(lim);
    		{
    		int mask = seed.sweepEdgeMask(0,sweep_counter);
    		if(mask==7) 
    			{ return(contactCount[mask]);
    			}
    		int count = contactCount[mask];
    		if(count>best) { best = count; }
    		}
    	}
    	return(best);
    }
    

    // set the contents of a cell, and maintain the books
    public YChip SetBoard(YCell c,YChip ch)
    {	YChip old = c.chip;
    	if(c.onBoard)
    	{
    	// remove from the old owner's list, playerIndex(null) is not the owner
    	if(old!=null) { chips_on_board--; occupiedCells[playerIndex(old)].QRRemove(c);emptyCells.QRPush(c);  }
     	if(ch!=null) { chips_on_board++; emptyCells.QRRemove(c); occupiedCells[playerIndex(ch)].QRPush(c); }
    	}
       	c.chip = ch;
    	return(old);
    }
    //
    // accept the current placements as permanent
    //
    public void acceptPlacement()
    {	
        droppedDestStack.clear();
        pickedSourceStack.clear();
        stateStack.clear();
        pickedObject = null;
     }
    //
    // undo the drop, restore the moving object to moving status.
    //
    private YCell unDropObject()
    {	YCell rv = droppedDestStack.pop();
    	setState(stateStack.pop());
    	pickedObject = SetBoard(rv,null); 	// SetBoard does ancillary bookkeeping
    	return(rv);
    }
    // 
    // undo the pick, getting back to base state for the move
    //
    private void unPickObject()
    {	YCell rv = pickedSourceStack.pop();
    	setState(stateStack.pop());
    	SetBoard(rv,pickedObject);
    	pickedObject = null;
    }
    
    // 
    // drop the floating object.
    //
    private void dropObject(YCell c)
    {
       droppedDestStack.push(c);
       stateStack.push(board_state);
       
       switch (c.rackLocation())
        {
        default:
        	throw G.Error("Not expecting dest " + c.rackLocation);
        case Black_Chip_Pool:
        case White_Chip_Pool:		// back in the pool, we don't really care where
        	pickedObject = null;
            break;
        case BoardLocation:	// already filled board slot, which can happen in edit mode
        case EmptyBoard:
            lastDroppedObject = pickedObject.getAltDisplayChip(c);
           	SetBoard(c,pickedObject);
            pickedObject = null;
            break;
        }
     }
    //
    // true if c is the place where something was dropped and not yet confirmed.
    // this is used to mark the one square where you can pick up a marker.
    //
    public boolean isDest(YCell c)
    {	return(droppedDestStack.top()==c);
    }
    
	//get the index in the image array corresponding to movingObjectChar 
    // or HitNoWhere if no moving object.  This is used to determine what
    // to draw when tracking the mouse.
    // caution! this method is called in the mouse event process
    public int movingObjectIndex()
    { YChip ch = pickedObject;
      if(ch!=null)
    	{	return(ch.chipNumber()); 
    	}
      	return (NothingMoving);
    }
    public YCell getCell(char col,int row)
    {
    	YCell r[] = board[row-1];
    	return(r[col-'A']);
    }
   /**
     * get the cell represented by a source code, and col,row
     * @param source
     * @param col
     * @param row
     * @return
     */
    private YCell getCell(YId source, char col, int row)
    {
        switch (source)
        {
        default:
        	throw G.Error("Not expecting source " + source);
        case BoardLocation:
        	return(getCell(col,row));
        case Black_Chip_Pool:
        	return(blackChipPool);
        case White_Chip_Pool:
        	return(whiteChipPool);
        } 	
    }
    /**
     * this is called when copying boards, to get the cell on the new (ie current) board
     * that corresponds to a cell on the old board.
     */
    public YCell getCell(YCell c)
    {
    	return((c==null)?null:getCell(c.rackLocation(),c.col,c.row));
    }
	// pick something up.  Note that when the something is the board,
    // the board location really becomes empty, and we depend on unPickObject
    // to replace the original contents if the pick is cancelled.
    private void pickObject(YCell c)
    {	pickedSourceStack.push(c);
    	stateStack.push(board_state);

        switch (c.rackLocation())
        {
        default:
        	throw G.Error("Not expecting rackLocation " + c.rackLocation);
        case BoardLocation:
        	{
            lastPicked = pickedObject = c.topChip();
         	lastDroppedObject = null;
			SetBoard(c,null);
        	}
            break;

        case Black_Chip_Pool:
        case White_Chip_Pool:
        	lastPicked = pickedObject = c.topChip();
        }
    }
    //	
    //true if cell is the place where something was picked up.  This is used
    // by the board display to provide a visual marker where the floating chip came from.
    //
    public boolean isSource(YCell c)
    {	return(c==pickedSourceStack.top());
    }
    public YCell getSource() { return(pickedSourceStack.top()); }
    //
    // in the actual game, picks are optional; allowed but redundant.
    //

    private void setNextStateAfterDrop(replayMode replay)
    {
        switch (board_state)
        {
        default:
        	throw G.Error("Not expecting drop in state " + board_state);
        case Confirm:
        	setNextStateAfterDone(replay);
         	break;
        case Play:
        case PlayOrSwap:
			setState(YState.Confirm);
			break;
        case Puzzle:
			acceptPlacement();
            break;
        }
    }
    private void setNextStateAfterDone(replayMode replay)
    {	//G.Assert(chips_on_board+emptyCells.size()==fullBoard,"empty cells incorrect");
    	//G.Assert(chips_on_board==occupiedCells.size(),"occupied cells incorrect");
       	switch(board_state)
    	{
    	default: throw G.Error("Not expecting after Done state "+board_state);
    	case Gameover: break;
    	case ConfirmSwap: 
    		setState(YState.Play); 
    		break;
    	case Confirm:
    	case Puzzle:
    	case Play:
    	case PlayOrSwap:
    		setState(((chips_on_board==1)&&(whoseTurn==SECOND_PLAYER_INDEX)&&!swapped) 
    				? YState.PlayOrSwap
    				: YState.Play);
    		
    		break;
    	}
       	resetState = board_state;
    }
    private void doDone(replayMode replay)
    {	YCell dest = droppedDestStack.top();
    
        acceptPlacement();

        if (board_state==YState.Resign)
        {
            win[nextPlayer[whoseTurn]] = true;
    		setState(YState.Gameover);
        }
        else
        {	ufBookkeeping(dest,playerChip[whoseTurn]);
        	if(win[whoseTurn])
        		{
        		  setState(YState.Gameover); 
        		}
        	else if(emptyCells.size()==0) 
        	{ G.Error("should be won"); } 
        	else
        	{
        		setNextPlayer(replay);
        		setNextStateAfterDone(replay);
        		// for the user interface only, offer to resign if the opponent is securely connected
        		if(robot==null) { setInevitableLoser(opponentIsConnected(whoseTurn),whoseTurn); }
        	}
        }
    }
    //
    // true if player's opponent has a secure connection to all three edges.  Groups are
    // joined by links with two or more shared empty cells, and reach an edge through two or
    // more empty edge cells adjacent to the group.  Only cells not used by any other link or
    // edge connection count, so every intrusion can be answered.  This misses larger
    // templates, so it errs on the side of not suggesting.
    //
    private int linkSweep = 0;
    boolean opponentIsConnected(int player)
    {	int opp = nextPlayer[player];
    	YChip color = playerChip[opp];
    	CellStack stones = occupiedCells[opp];
    	int nstones = stones.size();
    	if(nstones<2) { return(false); }
    	linkSweep++;
    	int ngroups = 0;
    	int groupEdges[] = new int[nstones];
    	for(int i=0;i<nstones;i++)
    	{	YCell c = stones.elementAt(i);
    		if(c.linkSweep!=linkSweep) { groupEdges[ngroups] = markGroup(c,color,ngroups); ngroups++; }
    	}
    	int pairs[][] = new int[ngroups][ngroups];		// shared empty cells between two groups
    	int edges[][] = new int[ngroups][3];			// empty cells on an edge adjacent to a group
    	int privatePairs[][] = new int[ngroups][ngroups];
    	int privateEdges[][] = new int[ngroups][3];
    	int gs[] = new int[12];
    	// pass 0 counts the carriers of each link and edge connection, 
    	// pass 1 counts those carriers that are used by exactly one of them.
    	for(int pass=0;pass<2;pass++)
    	{
    	for(YCell e = allCells; e!=null; e=e.next)
    	{	if(e.topChip()!=null) { continue; }
    		int ng = adjacentGroups(e,color,gs);
    		int mask = e.edgeMask();
    		if(pass==0)
    		{	for(int i=0;i<ng;i++)
    			{	int g = gs[i];
    				for(int j=i+1;j<ng;j++) { pairs[g][gs[j]]++; pairs[gs[j]][g]++; }
    				for(int b=0;b<3;b++) { if(((mask&~groupEdges[g])&(1<<b))!=0) { edges[g][b]++; }}
    			}
    		}
    		else
    		{	int uses = 0;
    			int ug0 = -1, ug1 = -1, ub = -1;
    			for(int i=0;i<ng;i++)
    			{	int g = gs[i];
    				for(int j=i+1;j<ng;j++) { if(pairs[g][gs[j]]>=2) { uses++; ug0 = g; ug1 = gs[j]; ub = -1; }}
    				for(int b=0;b<3;b++) 
    				{ if((((mask&~groupEdges[g])&(1<<b))!=0) && (edges[g][b]>=2)) { uses++; ug0 = g; ug1 = -1; ub = b; }
    				}
    			}
    			if(uses==1)
    			{	if(ug1>=0) { privatePairs[ug0][ug1]++; privatePairs[ug1][ug0]++; }
    				else { privateEdges[ug0][ub]++; }
    			}
    		}
    	}}
    	// join groups with secure links, and collect the edges each set of groups reaches
    	int root[] = new int[ngroups];
    	for(int g=0;g<ngroups;g++) { root[g] = g; }
    	for(int g=0;g<ngroups;g++)
    	{	for(int h=g+1;h<ngroups;h++)
    		{	if(privatePairs[g][h]>=2) 
    			{ int rg = findRoot(root,g);
    			  int rh = findRoot(root,h);
    			  if(rg!=rh) { root[rh] = rg; }
        	}
        }
    }
    	int reach[] = new int[ngroups];
    	for(int g=0;g<ngroups;g++)
    	{	int m = groupEdges[g];
    		for(int b=0;b<3;b++) { if(privateEdges[g][b]>=2) { m |= (1<<b); }}
    		int r = findRoot(root,g);
    		reach[r] |= m;
    		if(reach[r]==Edges.All) { return(true); }
    	}
    	return(false);
    }
    private int findRoot(int root[],int g)
    {	while(root[g]!=g) { g = root[g]; }
    	return(g);
    }
    // mark the group containing c, return the edges it touches
    private int markGroup(YCell c,YChip color,int group)
    {	c.linkSweep = linkSweep;
    	c.linkGroup = group;
    	int mask = c.edgeMask();
    	for(int dir=c.nAdjacentCells()-1; dir>=0; dir--)
    	{	YCell n = c.exitTo(dir);
    		if((n!=null) && (n.linkSweep!=linkSweep) && (n.topChip()==color)) { mask |= markGroup(n,color,group); }
    	}
    	return(mask);
    }
    // fill gs with the distinct groups adjacent to empty cell e, return the count
    private int adjacentGroups(YCell e,YChip color,int gs[])
    {	int ng = 0;
    	for(int dir=e.nAdjacentCells()-1; dir>=0; dir--)
    	{	YCell n = e.exitTo(dir);
    		if((n!=null) && (n.topChip()==color) && (n.linkSweep==linkSweep))
    		{	int g = n.linkGroup;
    			boolean dup = false;
    			for(int i=0;i<ng;i++) { if(gs[i]==g) { dup = true; }}
    			if(!dup) { gs[ng++] = g; }
    		}
    	}
    	return(ng);
    }


void doSwap(replayMode replay)
{	YId c = playerColor[0];
	YChip ch = playerChip[0];
	playerColor[0]=playerColor[1];
	playerChip[0]=playerChip[1];
	playerColor[1]=c;
	playerChip[1]=ch;
	YCell cc = playerCell[0];
	playerCell[0]=playerCell[1];
	playerCell[1]=cc;
	CellStack t = occupiedCells[0];
	occupiedCells[0] = occupiedCells[1];
	occupiedCells[1] = t;
	swapped = !swapped;
	switch(board_state)
	{	
	default: 
		throw G.Error("Not expecting swap state "+board_state);
	case Play:
		// some damaged game records have double swap
		if(replay==replayMode.Live) { G.Error("Not expecting swap state "+board_state); }
		//$FALL-THROUGH$
	case PlayOrSwap:
		  setState(YState.ConfirmSwap);
		  break;
	case ConfirmSwap:
		  setState(YState.PlayOrSwap);
		  break;
	case Gameover:
	case Puzzle: break;
	}
	}
	
    public boolean Execute(commonMove mm,replayMode replay)
    {	Ymovespec m = (Ymovespec)mm;
        if(replay.animate) { animationStack.clear(); }

        //G.print("E "+m+" for "+whoseTurn+" "+state);
        switch (m.op)
        {
		case MOVE_SWAP:	// swap colors with the other player
			doSwap(replay);
			break;
        case MOVE_DONE:

         	doDone(replay);

            break;

        case MOVE_DROPB:
        	{
			YChip po = pickedObject;
			YCell dest =  getCell(YId.BoardLocation,m.to_col,m.to_row);
			YCell src = getSource();
			if(isSource(dest)) 
				{ unPickObject(); 
				}
				else 
				{
				switch(board_state)
				{
				case Puzzle:	
					break;
				default:
					// drop twice in a row, undo the previous drop, as in hex.  Old game records
					// do this, and otherwise the earlier stones stay on the board.
					if(droppedDestStack.size()>0) { unDropObject(); } 
					if(pickedSourceStack.size()>0) { unPickObject(); }
					break;
				}
				if(pickedObject==null)
				{
					pickObject(src=playerCell[whoseTurn]);
				}
				m.chip = po = pickedObject;
	            dropObject(dest);
	            /**
	             * if the user clicked on a board space without picking anything up,
	             * animate a stone moving in from the pool.  For Hex, the "picks" are
	             * removed from the game record, so there are never picked stones in
	             * single step replays.
	             */
	            if(replay.animate && (po==null))
	            	{ animationStack.push(src);
	            	  animationStack.push(dest); 
	            	}
	            setNextStateAfterDrop(replay);
				}
        	}
             break;

        case MOVE_PICK:
 		case MOVE_PICKB:
        	// come here only where there's something to pick, which must
 			{
 			YCell src = getCell(m.source,m.to_col,m.to_row);
 			if(isDest(src)) { unDropObject(); }
 			else
 			{
        	// be a temporary p
        	pickObject(src);
        	switch(board_state)
        	{
        	case Puzzle:
         		break;
        	case Confirm:
        		setState(((chips_on_board==1) && !swapped) ? YState.PlayOrSwap : YState.Play);
        		break;
        	default: ;
        	}}}
            break;

        case MOVE_DROP: // drop on chip pool;
        	if(pickedObject!=null)
        	{
            YCell dest = getCell(m.source,m.to_col,m.to_row);
            if(isSource(dest)) { unPickObject(); }
            else { dropObject(dest); }
        	}
            break;
 
        case MOVE_START:
            setWhoseTurn(m.player);
            acceptPlacement();
            int nextp = nextPlayer[whoseTurn];
            // standardize the gameover state.  Particularly importing if the
            // sequence in a game is resign/start
            setState(YState.Puzzle);	// standardize the current state
            if((win[whoseTurn]=sweepWin(whoseTurn))
               ||(win[nextp]=sweepWin(nextp)))
               	{ setState(YState.Gameover); 
               	}
            else {  setNextStateAfterDone(replay); }

            break;

       case MOVE_RESIGN:
    	   	setState(unresign==null?YState.Resign:unresign);
            break;
       case MOVE_EDIT:
        	acceptPlacement();
            setState(YState.Puzzle);
 
            break;
		case MOVE_LOSEGAMEONTIME:
			win[whoseTurn^1] = true;
			setState(YState.Gameover);
			break;
		case MOVE_OTHERRESIGN:	// the player not on move resigned
		case MOVE_GAMEOVERONTIME:
			win[whoseTurn] = true;
			setState(YState.Gameover);
			break;

        default:
        	cantExecute(m);
        }
        return (true);
    }

    // legal to hit the chip storage area
    public boolean LegalToHitChips(int player)
    {
        switch (board_state)
        {
        default:
        	throw G.Error("Not expecting Legal Hit state " + board_state);
        case PlayOrSwap:
        case Play:
        	// for pushfight, you can pick up a stone in the storage area
        	// but it's really optional
        	return(player==whoseTurn);
        case Confirm:
		case ConfirmSwap:
		case Resign:
		case Gameover:
			return(false);
        case Puzzle:
            return ((pickedObject!=null)?(pickedObject==playerChip[player]):true);
        }
    }

    public boolean LegalToHitBoard(YCell c)
    {	if(c==null) { return(false); }
        switch (board_state)
        {
		case Play:
		case PlayOrSwap:
			return(c.isEmpty());
		case ConfirmSwap:
		case Gameover:
		case Resign:
			return(false);
		case Confirm:
			return(isDest(c));
        default:
        	throw G.Error("Not expecting Hit Board state " + board_state);
        case Puzzle:
            return ((pickedObject==null)==(c.topChip()!=null));
        }
    }
    
    
 /** assistance for the robot.  In addition to executing a move, the robot
    requires that you be able to undo the execution.  The simplest way
    to do this is to record whatever other information is needed before
    you execute the move.  It's also convenient to automatically supply
    the "done" confirmation for any moves that are not completely self
    executing.
    */
    public void RobotExecute(Ymovespec m)
    {
        robotState.push(board_state); //record the starting state. The most reliable
        // to undo state transistions is to simple put the original state back.
        
        //G.Assert(m.player == whoseTurn, "whoseturn doesn't agree");

        if (Execute(m,replayMode.Replay))
        {
            if (m.op == MOVE_DONE)
            {
            }
            else if (DoneState())
            {	
                doDone(replayMode.Replay);
                
            }
            else
            {
            	throw G.Error("Robot move should be in a done state");
            }
        }
        
    }
 

   //
    // un-execute a move.  The move should only be unexecuted
    // in proper sequence.  This only needs to handle the moves
    // that the robot might actually make.
    //
    public void UnExecute(Ymovespec m)
    {
        //System.out.println("U "+m+" for "+whoseTurn);
    	YState state = robotState.pop();
    	ufInvalid = true;
        switch (m.op)
        {
        default:
   	    	throw G.Error("Can't un execute " + m);
        case MOVE_DONE:
            break;
            
        case MOVE_SWAP:
        	setState(state);
        	doSwap(replayMode.Replay);
        	break;
        case MOVE_DROPB:
        	SetBoard(getCell(m.to_col,m.to_row),null);
        	break;
        case MOVE_RESIGN:
            break;
        }
        setState(state);
        if(whoseTurn!=m.player)
        {	moveNumber--;
        	setWhoseTurn(m.player);
        }
 }
  
 public commonMove getRandomMove(Random r)
 {
	 YCell c = emptyCells.elementAt(r.nextInt(emptyCells.size()));
	 return(new Ymovespec(MOVE_DROPB,c,whoseTurn));
 }
 
 public CommonMoveStack  getMoveList(CommonMoveStack all,int offset,int skip)
 {	
 	
 	switch(board_state)
 	{
 	default: throw G.Error("Not expecting state %s",board_state);
 	case Confirm:
 	case Resign:
 	case ConfirmSwap:
 		if(offset==1) { all.push(new Ymovespec(MOVE_DONE,whoseTurn));}
 		break;
 	case PlayOrSwap:
 		if(offset==1) { all.push(new Ymovespec(SWAP,whoseTurn)); }
		//$FALL-THROUGH$
	case Play:
	 	for(int idx= 0, lim = emptyCells.size(); idx<lim; idx++)
	 	{
	 	 YCell c = emptyCells.elementAt(idx);
	 	 if(c.cellInThreadGroup(offset,skip))
	 	 {
	 	 all.addElement(new Ymovespec(MOVE_DROPB,c,whoseTurn));
	 	 }
	 	}
	 	break;
 	}
 	if(all.size()==0) 
 		{ p1("No moves"); 
 		}
 	return(all);
 }
 
 public void initRobotValues(YPlay ro)
 {	robot = ro;
 }

 YPlay robot = null;
 public boolean p1(String msg)
 {
 	if(G.p1(msg) && (robot!=null))
 	{	String dir = "g:/share/projects/boardspace-html/htdocs/y/ygames/robot/";
 		robot.saveCurrentVariation(dir+msg+".sgf");
 		return(true);
 	}
 	return(false);
 }

 
 // small ad-hoc adjustment to the grid positions
 public void DrawGridCoord(Graphics gc, Color clt,int xpos, int ypos, int cellsize,String txt)
 {  
 	GC.Text(gc, false, xpos, ypos, -1, 0,clt, null, txt);
 }
 /**
  * draw the grid according to the specified grid style.  This may
  * include drawing cells, lines, dots or other bits of board representation
  * as well as the usual row and column numbers.
  * @param gc
  * @param boardRect
  * @param use_grid
  * @param backgroundColor
  * @param pointColor
  * @param lineColor
  * @param gridColor
  */
 public void DrawGrid(Graphics gc, Rectangle boardRect, boolean use_grid,
         Color backgroundColor, Color pointColor, Color lineColor, Color gridColor)
     {
	 int ypos0 = G.Bottom(boardRect);
	 int xpos0 = G.Left(boardRect);
	 if(drawing_style==DrawingStyle.STYLE_LINES)
	 {
	 for(YCell c =allCells; c!=null; c=c.next)
	 {
         // draw a small dot to mark the center position
         int ypos = ypos0 - cellToY(c);
         int xpos = xpos0 + cellToX(c);
         int POINTRADIUS = 1;

         if(c.linkCount()>0) 
         	{GC.cacheAACircle(gc, xpos, ypos, POINTRADIUS, pointColor,  backgroundColor, true);
         	}
         GC.setColor(gc,lineColor);

         // draw lines to the adjacent positions
         for (int dir = 0; dir < c.nAdjacentCells(); dir++)
         { // this convolution is to find the 6 adjacent board positions
           // and draw a line to each of them if it's a valid board position
        	 YCell nc = c.exitTo(dir);
             if (nc!=null)
             {
                 int nypos = ypos0-cellToY(nc);
                 int nxpos = xpos0 + cellToX(nc);
                 gc.drawLine(xpos, ypos, nxpos, nypos);
             }
         }
     }}
	 if(use_grid)
	 	{
		 // letters across the bottom
		 {
		 YCell row0[] = board[0];
		 YCell row1[] = board[1];
		 int row0len = row0.length;
		 for(int i=0;i<row0len;i++)
		 {
		 YCell r0 = row0[i];
		 YCell r1 = row1[i];
		 drawGridPair(gc,r0,r1,gridColor,xpos0,ypos0,""+r0.col);
		 }}
		 
		 for(YCell row0[] : board)
		 {	int row0len = row0.length;
		 	YCell r0 = row0[0];
		 	drawGridPair(gc,r0,row0[1],gridColor,xpos0,ypos0,""+r0.col+r0.row);
		 	YCell r2 = row0[row0len-1];
		 	drawGridPair(gc,r2,row0[row0len-2],gridColor,xpos0,ypos0,""+r2.col+r2.row);
		 }
	 	}
     }
 private void drawGridPair(Graphics gc,YCell r0,YCell r1,Color gridColor,int xpos0,int ypos0,String msg)
 {
	 int x0 = cellToX(r0);
	 int x1 = cellToX(r1);
	 int y0 = cellToY(r0);
	 int y1 = cellToY(r1);
	 int xpos = xpos0+G.interpolate(-0.6, x0,x1);
	 int ypos = ypos0-G.interpolate(-0.6, y0,y1);
	 FontMetrics fm = GC.getFontMetrics(gc);
	 DrawGridCoord(gc, gridColor,xpos-fm.stringWidth(msg)/2,ypos+fm.getHeight()/2,G.distanceSQ(x0, x1, y0, y1),msg);
 }

 double scale = 1.0;
 double xoff = 0;
 double yoff = 0;
 public void SetDisplayRectangle(Rectangle r)
 {
	 super.SetDisplayRectangle(r);
	 int w = G.Width(r);
	 int h = G.Height(r);
	 scale = Math.min(w,h)*0.75;
	 xoff = (w-scale)/2+w*0.02;
	 yoff = (h-scale)/2-h*0.02;
	 }
 public int cellToX(YCell c) {
	 return((int)(scale*c.xloc+xoff));
}
 
public int cellToY(YCell c) {
		return((int)(scale*c.yloc+yoff));
}
	
boolean ufInvalid = false;	// if unmake_move is called, all bets are off
public void ufBookkeeping(YCell dest,YChip po)
{	if(ufInvalid)
	{
	 win[whoseTurn] = sweepWin(whoseTurn);
	}
	else if(dest!=null)
	{
		int mask = dest.ufBookkeeping(po);
		int target = Edges.All;
		boolean shouldbe = (mask&target) == target;
		win[whoseTurn] = shouldbe;
		/*
		 * 
		 *   
		// testing
		boolean win = sweepWin(whoseTurn)
		if(win!=shouldbe)
		{
			G.print("win mismatch ",win2," ",win," ",shouldbe);
		}
		*/
	}
}
}