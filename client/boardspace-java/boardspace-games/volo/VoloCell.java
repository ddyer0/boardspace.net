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
package volo;

import lib.Random;

import lib.OStack;
import online.game.*;
class CellStack extends OStack<VoloCell>
{
	public VoloCell[] newComponentArray(int n) { return(new VoloCell[n]); }
}
/**
 * specialized cell used for the game volo, not for all games using a volo board.
 * <p>
 * the game volo needs only a single object on each cell, or empty.
 *  @see chipCell 
 *  @see stackCell
 * 
 * @author ddyer
 *
 */
public class VoloCell extends chipCell<VoloCell,VoloChip> implements VoloConstants,PlacementProvider
{	
	int sweep_counter;		// the sweep counter for which blob is accurate
	int cellNumber = -1;
	int lastPlaced = -1;			// sequence number when a bird last landed here
	int lastEmptied = -1;			// sequence number when a bird last left here
	int lastCaptured = -1;			// sequence number when a bird was removed by clearing a zone
	VoloChip lastContents = null;	// the bird that was removed
	public int getLastPlacement(boolean empty) 
	{	return empty ? lastEmptied : lastPlaced;
	}
	public void copyFrom(VoloCell ot)
	{	super.copyFrom(ot);
		lastPlaced = ot.lastPlaced;
		lastEmptied = ot.lastEmptied;
		lastCaptured = ot.lastCaptured;
		lastContents = ot.lastContents;
	}
	public void reInit()
	{	super.reInit();
		lastPlaced = -1;
		lastEmptied = -1;
		lastCaptured = -1;
		lastContents = null;
	}
	public VoloCell(Random r,VoloId rack) { super(r,rack); }		// construct a cell not on the board
	public VoloCell(VoloId rack,char c,int r) 		// construct a cell on the board
	{	super(cell.Geometry.Hex,rack,c,r);
	};
	public VoloId rackLocation() { return((VoloId)rackLocation); }


	 //
	 // get the other end of a line from c in direction dir for distance dist
	 //
	 public VoloCell getEndOfLine(int dir,int dist)
	 {	VoloCell c = this;
	 	while(dist-->0 && (c!=null)) { c = c.exitTo(dir); }
	 	return(c);
	 }
	 
	// true if some adjacent cell has the same chip as we do. 
	// in other words, if this cell is part of a blob or is an isolated stone
	public boolean hasFriendlyNeighbors()
	{	for(int lim = geometry.n-1; lim>=0; lim--)
		{	VoloCell c = exitTo(lim);
			if((c!=null)&&(c.chip==chip)) { return(true); }
		}
		return(false);
	}

	// constructor a cell not on the board, with a chip.  Used to construct the pool chips
	public VoloCell(VoloChip cont)
	{	super();
		chip = cont;
		onBoard=false;
	}

}