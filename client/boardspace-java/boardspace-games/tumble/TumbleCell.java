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
package tumble;
import lib.OStack;
import lib.Random;

import online.game.PlacementProvider;
import online.game.stackCell;
import online.game.cell;

class CellStack extends OStack<TumbleCell>
{
	public TumbleCell[] newComponentArray(int n) { return(new TumbleCell[n]); }
}
public class TumbleCell extends stackCell<TumbleCell,TumbleChip> implements TumbleConstants,PlacementProvider
{	public TumbleChip[] newComponentArray(int n) { return(new TumbleChip[n]); }
	int lastPlaced = -1;			// sequence number when a tumble last ended here
	int lastEmptied = -1;			// sequence number when a stack was last moved from here
	public int getLastPlacement(boolean empty) {
		return empty ? lastEmptied : lastPlaced;
	}
	public void copyFrom(TumbleCell ot)
	{	super.copyFrom(ot);
		lastPlaced = ot.lastPlaced;
		lastEmptied = ot.lastEmptied;
	}
	public void reInit()
	{	super.reInit();
		lastPlaced = -1;
		lastEmptied = -1;
	}
	// constructor
	public boolean isAKing = false;
	
	// constructor
	public TumbleCell(char c,int r,TumbleId rack) 
	{	super(cell.Geometry.Oct,c,r);
		rackLocation = rack;
	}
	public TumbleCell(Random rv,char c,int r,TumbleId rack)
	{	super(rv,cell.Geometry.Standalone,c,r);
		rackLocation = rack;
		onBoard=false;
	}
	public TumbleId rackLocation() { return((TumbleId)rackLocation); }

	public int stackBaseLevel() { return(1); }
	
	

}
