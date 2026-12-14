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

import com.codename1.ui.Font;

import lib.G;
import lib.MultiGlyph;
import lib.Text;
import lib.TextChunk;
import lib.TextGlyph;
import lib.Tokenizer;
import online.game.*;
import lib.ExtendedHashtable;

public class VoloMovespec extends commonMove implements VoloConstants
{	// this is the dictionary of move names
    static ExtendedHashtable D = new ExtendedHashtable(true);

    static
    {	// load the dictionary
        // these int values must be unique in the dictionary
    	addStandardMoves(D,	// this adds "start" "done" "edit" and so on.
        	"Pick", MOVE_PICK,
        	"Pickb", MOVE_PICKB,
        	"Drop", MOVE_DROP,
        	"Dropb", MOVE_DROPB,
        	"Slide",MOVE_SLIDE,
        	"Select",MOVE_SELECT);
     }
    //
    // variables to identify the move
    VoloId source; // where from/to
    char to_col; // for from-to moves, the destination column
    int to_row; // for from-to moves, the destination row
    char from_col;	// starting point for move
    int from_row;
    VoloId direction;	// direction of the line of birds
    int nchips;		// number of birds in the line, less one
    VoloChip chip = null;	// the bird being placed, selected or flown, or removed by clearing a zone. For the game log icons
    boolean clearing = false;	// a select that clears a zone, rather than selecting a line to fly
    
    public VoloMovespec()// default constructor
    {
    } 
    // constructor for robot drop moves
    public VoloMovespec(int opc,char c,int r,int pl)
    {	from_col = to_col = c;
    	op = opc;
    	from_row = to_row = r;
    	player = pl;
    	source = VoloId.BoardLocation;
    }
    public VoloMovespec(int opc,int pl)
    {	player = pl;
    	op = opc;
    }
    // constructor for slide moves
    public VoloMovespec(int opc,char c,int r,VoloId dir,int n,char to_c,int to_r,int pla)
    {	op = opc;
    	player = pla;
    	to_col = to_c;
    	to_row = to_r;
    	from_col = c;
    	from_row = r;
    	direction = dir;
    	nchips = n;
    }
    /* constructor */
    public VoloMovespec(String str, int p)
    {
        parse(new Tokenizer(str), p);
    }

    public boolean Same_Move_P(commonMove oth)
    {
        VoloMovespec other = (VoloMovespec) oth;

        return ((op == other.op) 
				&& (source == other.source)
				&& (to_row == other.to_row) 
				&& (to_col == other.to_col)
				&& (from_col == other.from_col)
				&& (from_row == other.from_row)
				&& (nchips == other.nchips)
				&& (direction == other.direction)
				&& (player == other.player));
    }

    public void Copy_Slots(VoloMovespec to)
    {	super.Copy_Slots(to);
        to.to_col = to_col;
        to.to_row = to_row;
        to.source = source;
        to.direction = direction;
        to.nchips = nchips;
        to.from_row = from_row;
        to.from_col = from_col;
        to.chip = chip;
        to.clearing = clearing;
    }

    public commonMove Copy(commonMove to)
    {
        VoloMovespec yto = (to == null) ? new VoloMovespec() : (VoloMovespec) to;

        // we need yto to be a VoloMovespec at compile time so it will trigger call to the 
        // local version of Copy_Slots
        Copy_Slots(yto);

        return (yto);
    }

    /* parse a string into the state of this move.  Remember that we're just parsing, we can't
     * refer to the state of the board or the game.  This parser follows the recommended practice
     * of keeping it very simple.  A move spec is just a sequence of tokens parsed by calling
     * nextToken
     * @param msg a string tokenizer containing the move spec
     * @param the player index for whom the move will be.
     * */
    private void parse(Tokenizer msg, int p)
    {
        String cmd = firstAfterIndex(msg);
        player = p;
        op = D.getInt(cmd, MOVE_UNKNOWN);
        switch (op)
        {
        case MOVE_UNKNOWN:
        	throw G.Error("Can't parse %s", cmd);
        case MOVE_DROPB:
	            source = VoloId.BoardLocation;
	            to_col = msg.charToken();
	            to_row = msg.intToken();

	            break;

		case MOVE_PICKB:
		case MOVE_SELECT:
            source = VoloId.BoardLocation;
            from_col = msg.charToken();
            from_row = msg.intToken();

            break;

        case MOVE_DROP:
        case MOVE_PICK:
            source = VoloId.get(msg.nextToken());

            break;

        case MOVE_START:
            player = D.getInt(msg.nextToken());

            break;
        case MOVE_SLIDE:
        	source = VoloId.BoardLocation;
        	from_col = msg.charToken();
        	from_row = msg.intToken();
        	direction = VoloId.get(msg.nextToken());
        	nchips = msg.intToken();
        	to_col = msg.charToken();
        	to_row = msg.intToken();
        	break;
        default:
            break;
        }
    }

    /** construct an abbreviated move string, mainly for use in the game log.  These
     * don't have to be parseable, they're intended only to help humans understand
     * the game record.
     * */
    public String shortMoveString()
    {
        switch (op)
        {
        case MOVE_SELECT:
            return ("" + from_col + " " + from_row);

        case MOVE_PICKB:
		case MOVE_DROPB:
            return (""+to_col + " " + to_row);

        case MOVE_DROP:
        case MOVE_PICK:
            return (source.shortName);

        case MOVE_DONE:
            return ("");
            
        case MOVE_SLIDE:
        	return(D.findUnique(op)+" "+from_col+from_row+"-"+direction.shortName+"-"+nchips+" "+to_col+to_row);

        default:
            return (D.findUniqueTrans(op));

        }
    }

    static double chipScale[] = {1.2,0.9,0.0,-0.5};
    // the leading icon of every move is in a wider "xxxxx" slot, big enough for a flock,
    // so the text after it lines up for drops and slides. TextGlyph sizes the art to the 
    // width of the slot, so a single bird is scaled by 3/5 to match the "xxx" birds, and 
    // centered at 0.3 of the width, where it would be in an "xxx" slot.
    static final String leadSlot = "xxxxx";
    static final double leadSize = 0.6;
    static final double leadOffset = -0.2;		// first bird's center, relative to the slot's center
    static double leadScale[] = {chipScale[0],chipScale[1]*leadSize,leadOffset,chipScale[3]};
    // a single bird followed by text
    private Text icon(commonCanvas v,Object... msg)
    {	Text m = TextChunk.create(G.concat(msg));
    	if(chip!=null)
    	{	m = TextChunk.join(TextGlyph.create("xxx",chip,v,chipScale),m);
    	}
    	return(m);
    }
    // a single bird at the start of the move, followed by text
    private Text leadIcon(commonCanvas v,Object... msg)
    {	Text m = TextChunk.create(G.concat(msg));
    	if(chip!=null)
    	{	m = TextChunk.join(TextGlyph.create(leadSlot,chip,v,leadScale),m);
    	}
    	return(m);
    }
    // the flock as overlapping birds, followed by text
    private Text flockIcon(commonCanvas v,Object... msg)
    {	Text m = TextChunk.create(G.concat(msg));
    	if(chip!=null)
    	{	// the birds span the lead slot: the first is where a single leading bird 
    		// is drawn, the last is at the right end.  Offsets are relative to the art 
    		// size, which is the slot width times chipScale[1].
    		MultiGlyph flock = MultiGlyph.create();
    		int n = nchips+1;
    		double span = -2*leadOffset/chipScale[1];
    		double step = (n>1) ? span/(n-1) : 0;
    		for(int i=0;i<n;i++)
    		{	// scale, x offset, y offset
    			// from the left, so a flock of one is where a single leading bird is
    			flock.append(chip,new double[] {leadSize,i*step-span/2,0});
    		}
    		m = TextChunk.join(TextGlyph.create(leadSlot,flock,v,chipScale),m);
    	}
    	return(m);
    }
    /* construct a move string for the game log, with icons for the birds */
    public Text shortMoveText(commonCanvas v,Font f)
    {
        switch (op)
        {
        case MOVE_SELECT:
        	// clearing a zone shows the removed bird, selecting the ends of the line to fly shows the mover
        	return (clearing ? leadIcon(v,"x ",from_col,from_row) : leadIcon(v,from_col,from_row));
		case MOVE_DROPB:
            return (leadIcon(v,to_col,to_row));
        case MOVE_SLIDE:
        	return (TextChunk.join(flockIcon(v,from_col,from_row,"-"),
        						   icon(v,to_col,to_row)));
        case MOVE_DONE:
            return (TextChunk.create(""));
        default:
        	return (TextChunk.create(shortMoveString()));
        }
    }
    /** construct a move string for this move.  These are the inverse of what are accepted
    by the constructors, and only secondarily human readable */
    public String moveString()
    {
		String indx = indexString();
		String opname = indx+D.findUnique(op)+" ";
        // adding the move index as a prefix provides numnbers
        // for the game record and also helps navigate in joint
        // review mode
        switch (op)
        {
        case MOVE_PICKB:
        case MOVE_SELECT:
	        return (opname+ from_col + " " + from_row);

		case MOVE_DROPB:
	        return (opname+to_col + " " + to_row);

        case MOVE_DROP:
        case MOVE_PICK:
            return (opname+source.shortName);

        case MOVE_START:
            return (indx+"Start P" + player);

        case MOVE_SLIDE:
        	return(opname+from_col+" "+from_row+" "+direction.shortName+" "+nchips+" "+to_col+" "+to_row);
        default:
            return (D.findUnique(op));
        }
    }

}
