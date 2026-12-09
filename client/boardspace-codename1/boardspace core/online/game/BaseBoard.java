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
package online.game;
import com.codename1.ui.geom.Point;
import lib.AR;
import lib.Digestable;
import lib.G;
import lib.IStack;
import lib.InternationalStrings;
import lib.Plog;
import lib.Random;
/**
 * this is the recommended lowest level class for Boardspace boards.  
 * It contains only a few things that ought to be common to any game
 * board implementation.   Subclasses of this class add functions for 
 * various types of board geometry, and subclasses of those are generally
 * the actual classes for particular games.
 * <p>
 * The visible interface which is eventually implemented by a game
 * board is (@link BoardProtocol)
 * @author ddyer
 * @see gBoard
 * @see hexBoard
 * @see rectBoard
 * @see triBoard
 * @see squareBoard
 * @see circBoard
 */
public abstract class BaseBoard implements Opcodes,Digestable,BoardProtocol
{	public Object clone() { throw G.Error("Do not call for %s",this); }
    /**
     * this is used to distinguish the true board from copies
     */
	protected final boolean DEBUG = G.DEBUG;
	private String name = "main";
	private int generation = 0;
	public String getName() { return(generation>0 ? "copy("+generation+") "+name : name); }
	public void setName(String s) { name = s; }
    /**
     * return true if we're an upside down view
     * @return
     */
	public boolean reverseView() { return false; }
	
	public String toString() { return("<"+getClass().getName()+" "+getName()+">"); }
	
	public int whoseTurn = -1; 		// player index who is to move next
	public int players_in_game = 2; // 2-6 players are supported
	private int colorMap[] = null;
    private int inevitableLoser = -1;
	public int[] getColorMap() { setColorMap(players_in_game); return(colorMap); }
	public void setColorMap(int map[], int players)
	{	if(players>0) { players_in_game = players; }
		if(map!=null) 
		{	int len = map.length;
			G.Assert(players<=0 || len>=players_in_game,"map long enough");
			for(int i=0;i<len;i++) { G.Assert(map[i]<len,"map in range"); }
			colorMap = AR.copy(map);
		}
		else { colorMap = AR.intArray(players_in_game); }
	}
	
	public void setColorMap(int n) 
	{
		if((colorMap==null) || (colorMap.length<n)) { colorMap = AR.intArray(n); } 
	}
	public int nPlayers() { return(players_in_game); }
	public boolean permissiveReplay = false;
    /**
     * set the current player
     * @param who
     */
	public void setWhoseTurn(int who)
    {	
        whoseTurn = (who<0)?0:who;
    }
	/**
	 * the current move number
	 */
    public int moveNumber = -1;		// move number within the game for public display
    /** true if player[index] has won.  In multiplayer games this is replaced
     * in the board initialization with a longer array instead of 2.
     */
    public boolean win[] = new boolean[2];
    /** the index of a player who is very likely to lose, so that player
     * should be offered the resign button, or -1.  This is only for the user
     * interface, and is maintained by games that have a suitable metric.
     */
    public void setInevitableLoser(boolean likely,int who) 
    { 	if(likely) { inevitableLoser = who; }
    	else if(inevitableLoser==who) 
    	{ // denote an "inevitable" loss that was recovered
    	  inevitableLoser = -(100+who); 
    	}
    }
    public boolean lossIsInevitable(int player) { return inevitableLoser==player; }
    
    /**
     * return true if the player has won "now".  This is used in scoring 2 player games.
     * @param pl
     * @return true if this player has won
     */
    public boolean WinForPlayer(int pl) { return(win[pl]); }
    public int scoreForPlayer(int pl)
    {
    	throw G.Error("should be defined for multiplayer games of %s",gametype);
    }
    /**
     * the type of the current game, which is printed into game records
     * and used to create duplicates boards in the "same" mode.
     */
    public String gametype = null; 			// remembers the current variation
     
    /** in games with some random initialization, this is the integer used to see the
     * random number sequence.   This is normally supplied by the lobby when launching
     * the game.
     */
    public long randomKey = 0;

    public final void doInit(String typ)
    	{ 
    	  doInit(typ,randomKey); 
    	}

    public void doInit() 
    { doInit(gametype,randomKey);
    }
    
    public final void doInit(String game,int rv) 
    { throw G.Error("can't exist, rv must be long"); 
    }
    /**
     * an mandatory method.  For games which always have 2 players, this
     * would be the normal "init to start" method.  Games with more players
     * or more initialization parameters must override this because this
     * two-argument method is called by clone() when copying a board
     * @param game
     * @param rv
     */
    public abstract void doInit(String game,long rv);

    /** return the current game move number.
     * this is mostly for show, but part of the robot move/unmove logic
     * requires that this number be unwound correctly.  Also, changes in
     * move number key line and column changes in the visible game log.
     * @return an integer
     */
	public int moveNumber() { return(moveNumber); }
	
	/** active move number is move number, plus 1 if another move 
	has been started.  This is usually the right number for 
    numberMenu.saveSequenceNumber
	*/
	public int activeMoveNumber()
	{
		return moveNumber() + ((movingObjectIndex()>=0)?1:0);
	}
	/** 
	 * return the index of the player whose turn it is.  Note that this
	 * is not strictly related to the position of players in other arrays.
	 * It's just the board's internal index.
	 * @return an integer index representing the current player
	 */
	public int whoseTurn() { return(whoseTurn); }
	/**
	 * return true if the board's current state should allow hitting the "done"
	 * key.  This method is normally overridden by the game's specific board class.
	 * @return true if the "done" button ought to be active
	 */
	public boolean DoneState() { return(false); }
	/** 
	 * true true if the board's current state should be digested and saved
	 * to check for repetitions.
	 * @return a hash code representing the board state
	 */
	public boolean DigestState() { return(DoneState()); }	// if this state should be digested.  Normally the same as DoneState()

	/**
	 * copy all relevant fields of this board from from_b
	 * @param from_b
	 */
	public void copyFrom(BaseBoard b)
	{	if(b == this) { G.Error("can't clone from myself"); }
		name = b.name;
		generation = b.generation+1;
		players_in_game = b.players_in_game;
		revision = b.revision;
		simultaneousTurnsAllowed = b.simultaneousTurnsAllowed;
		clientRevisionLevel = b.clientRevisionLevel;
		if(colorMap!=null && (colorMap.length!=b.colorMap.length)) { colorMap = new int[b.colorMap.length]; }
		if(win.length!=b.win.length) { win = new boolean[b.win.length]; }
		// copy the color map before the call to doInit, so if the initialization
		// for players depends on the color in some way (as in manhattan) the color map is correct.
		AR.copy(colorMap,b.colorMap);
		doInit(b.gametype,b.randomKey);
		AR.copy(win,b.win);
		inevitableLoser = b.inevitableLoser;
		whoseTurn = b.whoseTurn;
		moveNumber = b.moveNumber;
		permissiveReplay = b.permissiveReplay;
	}
	
	public long Digest(Random r)
	{
		long v = Digest(r,moveNumber);
		v ^= Digest(r,whoseTurn);
		v ^= Digest(r,revision);
		return v;
	}
	
	/**
	 * assert that all relevant fields of this board are the same as from_b
	 * @param from_b
	 */
	public void sameboard(BaseBoard from_b)
	{	G.Assert(win.length==nPlayers(), "wrong size win array, set it up in doInit");
		G.Assert((gametype==from_b.gametype) || gametype.equals(from_b.gametype),"gametype matches");
		G.Assert(revision==from_b.revision,"revision mismatch local %s from %s",revision,from_b.revision);
		G.Assert(clientRevisionLevel==from_b.clientRevisionLevel,"clientRevision mismatch");
		G.Assert(randomKey==from_b.randomKey,"randomkey mismatch");
		G.Assert(whoseTurn==from_b.whoseTurn,"whoseTurn mismatch");
		G.Assert(moveNumber==from_b.moveNumber,"moveNumber mismatch");
    	G.Assert(getState()==from_b.getState(),"state mismatch, is %s expected %s",getState(),from_b.getState());
		G.Assert(AR.sameArrayContents(win,from_b.win), "win mismatch");
	}
	public enum StateRole { Puzzle, Play, GameOver, Confirm, Resign, AcceptOrDecline, AcceptPending, DeclinePending, DrawPending, RepetitionPending, Other}
	public interface BoardState
	{	
		static final String ConfirmSwapDescription = "Click on Done to confirm swapping colors";
		static final  String ResignStateDescription = "Click on Done to confirm your resignation";
		static final  String PassStateDescription = "You have no legal moves.  Click on Done to pass";
		static final  String PuzzleStateDescription = "Rearrange things any way you want to";
		static final  String DrawStateDescription = "Click on Done to end the game as a Draw";
		static final  String OfferDrawStateDescription = "Click on Done to offer a draw";
		static final  String AcceptDrawStateDescription = "Click Done to accept a draw";
		static final  String DeclineDrawStateDescription = "Click Done to decline a draw";
		static final  String OfferedDrawStateDescription = "You have been offered a draw - Accept or Decline";
		static final  String ConfirmStateDescription = "Click on Done to confirm this move";
		static final  String ConfirmPassDescription = "Click on Done to confirm passing";
		static final  String DrawDescription = "A draw is offered.  Accept or Decline";
		static final  String DrawOfferDescription = "Click on Done to offer a draw";
		static final  String AcceptDrawPending = "Click on Done to accept a draw";
		static final  String DeclineDrawPending = "Click on Done to decline a draw";
		static final  String GameOverStateDescription = "Game Over";
	    static final String PlaceTileMessage = "Place a tile";
	    static final String CheckStateExplanation = "Escape from check";

	    static final  String IllegalRepetitionStateDescription = "Illegal due to repetition, try something else or resign";
		static String ConfirmNewRolesDescription = "Click on Done to confirm the new role assignments";
		
		public default StateRole getRole() { return StateRole.Other; }
		public default boolean GameOver() { return getRole()==StateRole.GameOver; }
		public default boolean Puzzle() { return getRole()==StateRole.Puzzle; }
		
		public int ordinal();
		public default boolean simultaneousTurnsAllowed() { return false; }
		
		public static  final  String[] StateStrings = {
				ConfirmSwapDescription,
				GameOverStateDescription,
				CheckStateExplanation,
				PlaceTileMessage,
				IllegalRepetitionStateDescription,
				AcceptDrawPending,
				DeclineDrawPending,
				ResignStateDescription,
				PassStateDescription,
				PuzzleStateDescription,
				DrawStateDescription,
				OfferDrawStateDescription,
				AcceptDrawStateDescription,
				DeclineDrawStateDescription,
				ConfirmStateDescription,
				ConfirmPassDescription,
				OfferedDrawStateDescription,
				DrawDescription,
				DrawOfferDescription,
				ConfirmNewRolesDescription,
		};
	};
	

    public boolean GameOver() 
    { 	BoardState state = getState();
    	return(state.GameOver()); 
    }
    /**
     * get the board state, 
     */
    public abstract BoardState getState();



    /**
 	* Override this method to encode a cell position within the board. We optionally encode "within the board" coordinates separately so the
	* pointing can take into account features such as zoom, rotate, and perspective.
	* these are normally provided by gBoard, but for a few classes they are
	* not.  In those cases, the entire getBoardCoords and getScreenCoords
	* methods would normally be overridden, making these unnecessary.
	* Otherwise, these are necessary because the board itself is usually scalable
	* in size, so raw coordinates need to be scaled.
    * @param x
     * @param y
     * @param cellsize
     * @return a point representing the mouse position
     * @see #decodeCellPosition
     */
	public Point encodeCellPosition(int x,int y,double cellsize)
	{	return( new Point((int)(x/cellsize),(int)(y/cellsize)));
	}
	/**
	 * Override this method to decode an encoded board position.  
	 *
	 * @param x
	 * @param y
	 * @param cellsize
	 * @return a new "point" representing the mouse position 
	 * @see #encodeCellPosition
	 */
	public Point decodeCellPosition(int x,int y,double cellsize)
	{	return(new Point((int)(x*cellsize),(int)(y*cellsize)));
	}
/* this is a rotation amount used by boards that display
   the board, rotated using GC tricks.  In that case the
   boardRect should reflect the actual screen coordinates
   of the board
*/
 
	/**
	 * 
	 * this is a default-default that will probably not be used by anyone,
	 * but if it is used it should be only to affect the default position
	 * of statically placed sprites.
	 * @return an integer
	 */
	public int cellSize() { return(20); }
	
	public void setPermissiveReplay(boolean tf) { permissiveReplay = tf; }	
    public long Digest(Random r,Digestable c) { return(c==null)?0:c.Digest(r); }
    // use * instead of just ^ to vastly improve the mixing
    public long Digest(Random r,int n) { return(r.nextLong()*(n^256464235)); }
    public long Digest(Random r,long n) { return(r.nextLong()*(n^246675775)); }
    public long Digest(Random r,boolean n) { return(r.nextLong()*(n?0x52342356:0x47568)); }
    public long Digest(Random r,boolean n[]) { long v=0; for(boolean b : n) { v ^= Digest(r,b); } return(v); }
    public long Digest(Random r,BoardState m) { return r.nextLong()*(m==null ? 1 : (m.ordinal()^7356356)); }
    
    public boolean sameContents(IStack a,IStack b)
    {
 	   return(a==null ? b==null : a.sameContents(b));
    }

   /**
    * Digest an array of cells in an alternate use
    * @param r
    * @param c
    * @return a long representing the alternate state of the array of cells
    */
   public long Digest(Random r,Digestable c[])
   {
	   long val = 0;
  		for(int i=0,lim=c.length;  i<lim; i++)
  		{
  			val ^= Digest(r,c[i]);
  		}
	   return(val);
   }
   
   public long Digest(Random r,Digestable[][]ar)
   {
	   long v=0;
	   for(Digestable[]aa : ar) { v ^= Digest(r,aa); }
	   return(v);
   }

   public long Digest(Random r,int[]arr)
   {
	   long v = 0;
	   for(int lim = arr.length-1; lim>=0; lim--)
	   	{ long d = r.nextLong();
	   	  v ^= d*arr[lim]; 
	   	}
	   return(v);
   }
   
	public void cantExecute(commonMove m)
	{	throw G.Error("Can't execute %s for %s", m,this);
	}
 
	public void cantUnExecute(commonMove m)
	{	
		throw G.Error("Can't unExecute %s for %s", m,this);
	}
	
	/*
	 * this scheme to downgrade revision to accomodate clients that are slightly out of date.
	 * requires a delicate dance.  Each client registers their maximum version as part of the
	 * primary registration of the player.   The check for restarting a game results in either
	 * a game record to be restored, which contains the version, or a not found, which means
	 * go ahead.  Before going, call checkClientRevision() to see if we need to downgrade
	 * the support level.  
	 * 
	 * This whole madness is needed for complex games like euphoria and viticulture, where there
	 * is a long tail of small bugs to be fixed.
	 * 
	 * To make this work, an individual game must implement getMaxRevisionLevel() to return the
	 * current maximum revision level, and in its doInit method must downgrade the revision
	 * level to getClientRevisionLevel() if necessary.  And (of course) do the right things
	 * if the revision is downgraded.
	 * 
	 * This is not quite a bulletproof scheme, because restarting a game with an older client
	 * might force a downgrade in the middle of a game.
	 * 
	 */
	private int clientRevisionLevel = -1;	// the lowest support level of all clients reporting
	public int revision = 0;				// the current active revision level
	
	// override this method in the game to be return(REVISION);
	public int getMaxRevisionLevel() { return(0); }	// default revision, most older and most simple games don't use it.
	public int getActiveRevisionLevel() { return(revision); }

	// called by the game doInit(..) to check for the need to downgrade
	public final int getClientRevisionLevel() { return(clientRevisionLevel); } 
	
	// called by game initialization as each client checks in
	public void setClientRevisionLevel(int n) 
	{	//Plog.log.addLog(G.uniqueName()," Set rev ",n," was ",clientRevisionLevel);
		if(n>0)
			{ 
			  if(clientRevisionLevel<0) { clientRevisionLevel = n; }
		      else if(n<clientRevisionLevel) 
		      	{ 
		    	  if(started) { Plog.log.addLog(G.uniqueName()," already started, reduce to ",n); }
		    	  clientRevisionLevel = n;
		      	} 
			}
	}
	
	// call this when replaying a new game, so the client revision level won't be a factor
	public void resetClientRevision() 
	{ 	clientRevisionLevel = -1;
		started = false; 
	}
	// call this from the doInit with a new revision level
	public void adjustRevision(int n)
	{ 
		//Plog.log.addLog("adjust revision to ",n," old is ",revision);
		revision = (clientRevisionLevel>=0 && clientRevisionLevel<n) ? clientRevisionLevel : n;
		// this isn't ideal, but this is a place that's always called;
		inevitableLoser = -1;
		//Plog.log.addLog("new rev is ",revision);
	}
	boolean started = false;
	// called from game initialization before the actual game starts.
	public boolean checkClientRevision()
	{	//G.print(G.uniqueName()+" Check rev from ",revision," to ",clientRevisionLevel);
		started = true;
		Plog.log.addLog("checkClientRevision client ",clientRevisionLevel," rev ",revision);
		if(clientRevisionLevel>=0 && revision>=0)
			{
			if (clientRevisionLevel<revision) 
			{ Plog.log.addLog(G.uniqueName()," Reinit to change revision from ",revision," to ",clientRevisionLevel);
			  revision = clientRevisionLevel;
			  doInit(); 
			  return(true);
			}
			if(clientRevisionLevel>getMaxRevisionLevel())
				{
				InternationalStrings s = G.getTranslations();
				G.infoBox(s.get(ClientOutOfDateMessage),
						s.get(UpdateClientMessage));
				}
			}
		return(false);
	}
	
	private boolean simultaneousTurnsAllowed = true;
	
	/**
	 * set the general availability of simultaneous moves, which defaults to true
	 * @param v
	 */
	public void setSimultaneousTurnsAllowed(boolean v)
	{
		simultaneousTurnsAllowed = v;
	}
	/**
	 * @return true if simultaneous turns are allowed in the current state
	 */
	public boolean simultaneousTurnsAllowed()
	{
		return simultaneousTurnsAllowed(getState());
	}
	public boolean simultaneousTurnsEverAllowed()
	{
		return simultaneousTurnsAllowed();
	}
	/**
	 * @param state one of the game's states
	 * @return true if simultaneous turns are allowed in a particular state, if they are allowed in general.
	 */
	public boolean simultaneousTurnsAllowed(BoardState state)
	{
		return simultaneousTurnsAllowed && state.simultaneousTurnsAllowed();
	}

	public boolean drawIsPossible() { return false; }
	public boolean canOfferDraw() { return false; }
	

}
