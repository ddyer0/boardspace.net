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
package quinamid;

import online.game.*;

import com.codename1.ui.Font;

import lib.ExtendedHashtable;
import lib.G;
import lib.MultiGlyph;
import lib.Text;
import lib.TextChunk;
import lib.TextGlyph;
import lib.Tokenizer;


public class QuinamidMovespec extends commonMove implements QuinamidConstants
{
    static ExtendedHashtable D = new ExtendedHashtable(true);

    static
    {
        // these int values must be unique in the dictionary
    	addStandardMoves(D,
        	"Pick", MOVE_PICK,
        	"Pickb", MOVE_PICKB,
        	"Drop", MOVE_DROP,
        	"Dropb", MOVE_DROPB,
			"OnBoard",MOVE_RACK_BOARD,
			"Shift",MOVE_SHIFT,
			"Rotate", MOVE_ROTATE);
   }

    QIds source; // where from/to
    QIds shift;
    char to_col; // for from-to moves, the destination column
    int to_row; // for from-to moves, the destination row
    int undoInfo;	// the undoInfo of the move before undoInfo, for UNDO
    QuinamidState state;
    QuinamidChip chip = null;	// the chip placed, for the game log icons
    public QuinamidMovespec()
    {
    } // default constructor
    /** constructor for robot moves */
    public QuinamidMovespec(int opcode,QIds src,char c,int r,int p)
    {	op = opcode;
    	source = src;
    	to_col = c;
    	to_row = r;
    	player = p;
    	
    }
    /** constuctor for robot shift moves

     */
    public QuinamidMovespec(int opcode,int board,QIds dir,int pl)
    {	op = opcode;
    	player = pl;
    	to_row = board;
    	shift = dir;
    }
    // constructor for swap
    public QuinamidMovespec(int opcode,int pl)
    {	op = opcode;
    	player = pl;
    }
   
    /* constructor */
    public QuinamidMovespec(String str, int p)
    {
        parse(new Tokenizer(str), p);
    }

    public boolean Same_Move_P(commonMove oth)
    {
    	QuinamidMovespec other = (QuinamidMovespec) oth;

        return ((op == other.op) 
				&& (source == other.source)
				&& (state == other.state)
				&& (undoInfo == other.undoInfo)
				&& (to_row == other.to_row) 
				&& (shift == other.shift)
				&& (to_col == other.to_col)
				&& (player == other.player));
    }

    public void Copy_Slots(QuinamidMovespec to)
    {	super.Copy_Slots(to);
        to.player = player;
        to.to_col = to_col;
        to.to_row = to_row;
        to.shift = shift;
        to.undoInfo = undoInfo;
        to.state = state;
        to.source = source;
        to.chip = chip;
    }

    public commonMove Copy(commonMove to)
    {
    	QuinamidMovespec yto = (to == null) ? new QuinamidMovespec() : (QuinamidMovespec) to;

        // we need yto to be a QuinamidMovespec at compile time so it will trigger call to the 
        // local version of Copy_Slots
        Copy_Slots(yto);

        return (yto);
    }

    /* parse a string into the undoInfo of this move.  Remember that we're just parsing, we can't
     * refer to the undoInfo of the board or the game.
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
        
        case MOVE_ROTATE:
	    	{
	    	char movee = msg.charToken();
	    	shift = QIds.get(msg.nextToken());
	    	source = QIds.BoardLocation;
	    	to_row = movee-'A';
	    	}
	    	break;
        case MOVE_SHIFT:
        	{
        	char movee = msg.charToken();
        	shift = QIds.get(msg.nextToken());
         	source = QIds.BoardLocation;
         	to_row = movee-'A';
         	}
        	break;
        case MOVE_RACK_BOARD:	// a robot move from the rack to the board
            source =QIds.get(msg.nextToken());	// white rack or black rack
 	        to_col = msg.charToken();			// destination cell col
	        to_row = msg.intToken();  			// destination cell row
	        break;
	        
        case MOVE_DROPB:
	       source = QIds.BoardLocation;
	       to_col = msg.charToken();
	       to_row = msg.intToken();
	       break;

		case MOVE_PICKB:
            source = QIds.BoardLocation;
            to_col = msg.charToken();
            to_row = msg.intToken();

            break;

        case MOVE_PICK:
            source = QIds.get(msg.nextToken());
            break;
            
        case MOVE_DROP:
            source = QIds.get(msg.nextToken());
            break;

        case MOVE_START:
            player = D.getInt(msg.nextToken());

            break;

        default:
            // simple commands

            break;
        }
    }

    static double chipScale[] = {1.8,0.9,0.0,-0.5};	// line height, art width, x offset, y offset
    // the board that moved, with the direction arrow drawn over it
    private lib.Drawable movementIcon()
    {	MultiGlyph glyph = MultiGlyph.create();
    	glyph.append(QuinamidChip.getBoard(to_row),new double[] {1.0,0,0.3});
    	glyph.append(QuinamidChip.movementIcon(shift,true),new double[] {0.8,0,0.3});
    	return(glyph);
    }
    /* construct a move string for the game log, with icons for the chips and board movements */
    public Text shortMoveText(commonCanvas v,Font f)
    {
        switch (op)
        {
		case MOVE_DROPB:
        case MOVE_RACK_BOARD:
        	{
        	Text m = TextChunk.create(G.concat(to_col,to_row));
        	if(chip!=null) { m = TextChunk.join(TextGlyph.create("xxxx",chip,v,chipScale),m); }
        	return m;
        	}
        case MOVE_ROTATE:
        case MOVE_SHIFT:
        	{
        	char ch = (char)('A'+to_row);
        	lib.Drawable art = movementIcon();
        	return TextChunk.join(TextGlyph.create("xxxxx",art,v,chipScale),TextChunk.create(""+ch));
        	}
        case MOVE_PICK:		// the drop that follows shows the chip
        case MOVE_DONE:
            return (TextChunk.create(""));
        default:
        	return (TextChunk.create(shortMoveString()));
        }
    }
    /* construct a move string for this move.  These are the inverse of what are accepted
    by the constructors, and are also human readable */
    public String shortMoveString()
    {
        switch (op)
        {
        case MOVE_PICKB:
            return (""+to_col + to_row);

		case MOVE_DROPB:
            return (to_col + " " + to_row);

        case MOVE_DROP:
        case MOVE_PICK:
            return source.shortName;
        case MOVE_RACK_BOARD:
        	return(source.shortName+" "+to_col + to_row);
        case MOVE_DONE:
            return ("");

        case MOVE_ROTATE:
        case MOVE_SHIFT:
    		{
    			char ch = (char)('A'+to_row); 
    			return(D.findUnique(op)+" "+ch+" "+shift.shortName);
    		}
    		
        default:
            return (D.findUniqueTrans(op));
       }
    }

    /* construct a move string for this move.  These are the inverse of what are accepted
    by the constructors, and are also human readable */
    public String moveString()
    {
		String indx = indexString();
		String opname = indx+D.findUnique(op)+" ";
         // adding the move index as a prefix provides numnbers
        // for the game record and also helps navigate in joint
        // review mode
        switch (op)
        {

        case MOVE_ROTATE:
        case MOVE_SHIFT:
        	{
        	char ch = (char)('A'+to_row); 
        	return(opname+ch+" "+shift.shortName);
        	}
        case MOVE_PICKB:
		case MOVE_DROPB:
	        return (opname + to_col + " " + to_row);

		case MOVE_RACK_BOARD:
			return(opname +source.shortName+" " + to_col +  " "+to_row	);
        case MOVE_PICK:
            return (opname+source.shortName);

        case MOVE_DROP:
             return (opname+source.shortName+ " "+to_row);

        case MOVE_START:
            return (indx+"Start P" + player);

        default:
            return (opname);
        }
    }

}
