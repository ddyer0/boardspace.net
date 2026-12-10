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
package util;

import com.codename1.ui.Display;

import bridge.*;
import bridge.ThreadDeath;
import common.GameInfo;
import lib.CanvasProtocol;
import lib.DataCache;
import lib.ExtendedHashtable;
import lib.FontManager;
import lib.G;
import lib.Http;
import lib.InternationalStrings;
import lib.OfflineGames;
import lib.Plog;
import lib.SoundManager;
import lib.Tokenizer;
import lib.UrlResult;
import lib.XFrame;
import lib.commonPanel;
import online.common.OnlineConstants;
import rpc.RpcReceiver;
import udp.PlaytableServer;
import udp.PlaytableStack;
import udp.UDPService;
import vnc.VNCService;

/**
 * this is an entry point for Java Web Start where JWS thinks it is launching
 * and application.  In this case, there is no intrinsic value for getCodeBase
 * or getDocumentBase, so we have to supply one all the time.
 *  
 * this can also be used in the mode where lots of parameters are supplied so no
 * web server is needed. The decision is made based on "serverkey" parameter, for
 * which a dummy value bypasses contacting the real server.
 * 
 * Overview of Java Web Start implementation for Boardspace.
 * 
 * The applets run a login dialog, and submits the result to the regular login form
 * at Boardspace.net, with the addition of a "from jws" tag.  The effect of this tag
 * is to make the output succinct and parseable by the applet, which parses the
 * result and creates parameters which match those which the regular login parameter
 * would have received from the web form.
 * 
 * The running applet is completely unaware it was started in any unusual way,
 * except when it terminates it needs to clean up by exiting the java vm
 * 
 * The .jnlp files which launch the web start process are in /java/ just
 * above the active class hierarchies.  They depend on a small server side
 * include to get the current class hierarchy.
 * 
 * JWS logins are annotated as JWS+ in the game.login log file.
 * 
 * @author ddyer
 *
 */
public class JWSApplication implements Config,OnlineConstants
{

	// this should be the complete set of applet parameters that
	// can ever be supplied, except for an indefinite number of
	// reviewer directories
	static final String DATALOCATION = "datalocation";
	static final String MAINCLASS = "mainclass";
	static final String ROOTNAME = "rootname";
    static final String OFFLINE = "offline";
    static final String FRAMEWIDTH = "framewidth";    
    static final String FRAMEHEIGHT = "frameheight";
    public static void checkHosts()
    {
        String serverName = G.getString(SERVERNAME,null);
        if(G.isJS())
        {
        	G.getJSVars();
        	serverName = G.js_host;
        	Http.setDefaultProtocol(G.js_protocol);
        }
        if (serverName == null)
        {
            URL codebase = G.getCodeBase();
            serverName = codebase.getHost();
        }
        
        Http.setHostName(serverName);	
    }
	private static void init()
    {
       //System.out.println("init");
        try
        {
            //do a definitive test in G.Composite instead
        	checkHosts();
            
            String serverName = Http.getHostName(); 	// setHostName blesses and normalizes the name

            if(G.offline())
            {	// get a list of supported games for offline viewing
             	String params = "&tagname=gamedir"+G.platformString();
             	// unencrypted version is getInfoURL
               	UrlResult result = Http.postEncryptedURL(serverName,getEncryptedURL,params,web_server_sockets);            	
        		if(result.error==null)
        		{	
        			Tokenizer tok = new Tokenizer(result.text,"\n\r,");
        			while(tok.hasMoreTokens())
        			{
        				int idx = tok.intToken();
        				tok.nextToken();	// skip the name
        				String dir = tok.nextToken();
        				G.putGlobal(REVIEWERDIR+idx,dir);
        			}
         		}
        		String info = G.getString(GameInfo.GAMEINFO, null);
        		if(info!=null) { GameInfo.parseInfo(info); }
            }

        }
        catch (Throwable err)
        {	
            Http.postError(null, "Error in FrameLauncher init", err);
        }
    }

 
    public static void StartLframe()
    {	try {
        Http.setDefaultProtocol(G.getString(PROTOCOL,null));
        InternationalStrings.initLanguage();
        String gn = G.getString(GameInfo.GAMENAME,null);
        String gt = G.getString(GameInfo.GAMETYPE, null);
        boolean isViewer = (gn!=null)
        					|| (gt!=null);
        if(isViewer) { G.setOffline(true); }
    	boolean offline = G.offline() ;
        boolean isVNC = G.getBoolean(G.VNCCLIENT,false);
        PlaytableServer server = isVNC ? PlaytableStack.getSelectedServer() : null;
    	boolean offlineLauncher = !isVNC && offline && !isViewer && offlineTableLauncher;
        boolean isTable = offline && !offlineLauncher && G.isTable() ;
        Class<?> cla = G.classForName(G.getString(MAINCLASS,""),true);
        
        if(cla==null)
        	{	cla = isViewer
        				? online.game.Game.class 
        				: isVNC|isTable|offlineLauncher
        					? lib.commonPanel.class
        					: G.classForName(G.getString(DefaultGameClass,""),true);
        	}
        if(cla==null) { cla = online.common.commonLobby.class; }        
        G.print("StartLframe "+cla.getName());
        G.setIdString(""+G.getCodeBase());
        commonPanel myL = (commonPanel) G.MakeInstance(cla);
        G.print("Myl "+myL);
        if (myL != null)
        {
            String rootname = G.getString(ROOTNAME,
            				isVNC
            					? server.getHostName()
            					: isTable 
            						? UDPService.getPlaytableName()
            						: gt != null 
            							? gt 
            							: gn!=null
            								? gn 
            								: G.getTranslations().get(offlineLauncher?LauncherName :LobbyName));
        	XFrame fr = new XFrame(rootname);
        	ExtendedHashtable sharedInfo = G.getGlobals();
            myL.init(sharedInfo,fr);
            
            if(isVNC|isTable|offlineLauncher)
            	{ 
            	  Class<?> vc = G.classForName(G.getString(VIEWERCLASS,""),true);
            	  if(vc==null) { vc = isVNC ? vnc.AuxViewer.class :  online.common.SeatingViewer.class; }

            	  if(isVNC && server.isRpc())
            	  {	// starting a rpc style viewer, the window will change but we want to establish a connection
            		RpcReceiver.start(server,sharedInfo,myL,fr);
            	  }
            	  else if(G.turnBased())
            	  {
            	   CanvasProtocol viewer = (CanvasProtocol)G.MakeInstance(online.common.TurnBasedViewer.class);
            	   // init first, then add to the frame, to avoid races in lockAndLoadImages
            	   viewer.init(sharedInfo,fr);
            	   myL.setCanvas(viewer);           		  
            	  }
            	  else if(vc!=null)
            	  {
                      
                      CanvasProtocol viewer = (CanvasProtocol)G.MakeInstance(vc);
            	  // init first, then add to the frame, to avoid races in lockAndLoadImages
            	  viewer.init(sharedInfo,fr);
            	  myL.setCanvas(viewer);
            	  }
            	}
            int fx = 5;
            int fy = 10;
            int fw = G.tableWidth();
            int fh = G.tableHeight();
            
            if(G.debug()&&(G.isTable()))
            {      	
            }
            else
            {
            double sc = G.getDisplayScale();
            fx = 100;
            fy = 50;
            fw = (int)(sc*G.getInt(FRAMEWIDTH,offlineLauncher?1000 : DEFAULTFRAMEWIDTH));
            fh = (int)(sc*G.getInt(FRAMEHEIGHT,offlineLauncher ? 700 : DEFAULTFRAMEHEIGHT));
            }
            fr.setContentPane(myL);
            // guests always get the default size, not the size remembered from a previous 
            // session, and don't save any preferences
            G.setGuestSession(guestUID.equals(G.getString(lib.ConnectionManager.UID,"")));
            fr.setInitialBounds(fx,fy,fw,fh );
            fr.setVisible(true);
      	 	G.print("running "+myL);
            myL.run();
            //System.out.println("root start");
          }
    }
    	catch (Throwable e)
    	{	G.print("Error in FrameLauncher outer loop ",e,e.getStackTrace());
    		Http.postError(null,"FrameLauncher outer run",e);
    	}	
    }

    public void runLframe()
    {	init();
		StartLframe();
    }

	
	

		public boolean runnable = true;
		public void runLogin(String serverName)
		{	
			// the global state table can be contaminated during play.  In case of 
			// a loop around, we save the original contents and restore it.
			ExtendedHashtable savedGlobals = G.getGlobals().copy();
			
			// remove this for cheerpj debugging, it doesn't work and doesn't cause a trap
			if(!(G.isCheerpj()||G.isJS())) { UDPService.start(false);	} // listen for tables
		  	G.doDelay(1000);
			UDPService.stop();
			Login login = new Login();
			// change this to skip the login and return true for impersonation login
			boolean impersonate = G.debug() && G.getBoolean("Impersonation",false);
			boolean webStarted = impersonate || login.initFromWebStart();
        	boolean vnc =  G.getBoolean(G.VNCCLIENT,false);
        	if(vnc || ( webStarted && !G.offline()))
        	{	
				runLframe();					
			}
        	if(vnc) { G.setOffline(false); }
        	// 
        	// restore the globals to their initial state, except serverName
        	//
        	serverName = G.getString(SERVERNAME,serverName);
        	savedGlobals.put(G.LANGUAGE,G.getString(G.LANGUAGE, DefaultLanguageName));
        	savedGlobals.put(SERVERNAME,serverName);
        	G.setGlobals(savedGlobals.copy());
        	
        	
  			// this delay is to avoid the mysterious "gc lockup" when recycling the login
			// window. It shouldn't be necessary, but IOS gets caught when closing down
			// the previous window is still in progress and a new one is created.
	        G.waitAWhile(this,500);
		}
		
		public void runOffline(String serverName)
		{	
	    	// the global state table can be contaminated during play.  In case of 
			// a loop around, we save the original contents and restore it.
			ExtendedHashtable savedGlobals = G.getGlobals().copy();
			OfflineGames.pruneOfflineGames(90);				
		  	runLframe();					
			// 
        	// restore the globals to their initial state, except serverName
        	//
        	serverName = G.getString(SERVERNAME,serverName);
        	savedGlobals.put(SERVERNAME, serverName);
        	G.setGlobals(savedGlobals.copy());
        	
        	// this delay is to avoid the mysterious "gc lockup" when recycling the login
			// window. It shouldn't be necessary, but IOS gets caught when closing down
			// the previous window is still in progress and a new one is created.
	        G.waitAWhile(this,100);
		}
		
		public void runMain(String args[])
		{ 	
			// must be first because it loads the defaults
			FontManager.setGlobalDefaultFont();	// set a reasonable global default
			// copy the web start parameters
			//G.print("local address "+G.getLocalIpAddress());
			for(int i=0; i<args.length-1; i+=2)
			{	String par = (args[i].toLowerCase());
				String arg = args[i+1];
				if(arg!=null) 
					{ G.putGlobal(par,arg);
					  Plog.log.addLog("put arg " ,par," ",arg);
					}
			}
			
			String serverName = G.getString(SERVERNAME,DEFAULT_SERVERNAME);
			Http.setHostName(serverName);
			//System.out.println("Servername "+serverName);
			G.print("Screen: ",G.screenSize()," = ",G.screenDiagonal());
			G.print("w ",G.getScreenWidth()," h ",G.getScreenHeight()," dpi ",G.getRealScreenDPI()," ppi ",G.getPPI()," scale ",G.getDisplayScale());
			G.print(G.screendpiDetails);
			if(G.debug()) 
    		{ 	boolean isJS = G.isJS();
    			G.print("\nOS: ",G.getOSInfo(),
    				 "\nPlaytable ",G.isTable(),
					 "\nreal playtable: ",G.isRealPlaytable(),
					 "\nreal InfinityTable: ",G.isRealInfinityTable(),
					 "\nreal LastGameBoard: ",G.isRealLastGameBoard(),
					 "\nreal mac: ",G.isRealMac(),
					 "\njavascript: ",G.isJavaScript()," js: ",isJS,
					 isJS ? G.getJSinfo() : "",
					 "\n");

    		}
			G.setDrawers(false);	// for lastgameboard
            if(G.isJS())
            {	G.print("setting proxy for javascript");
            	Display.getInstance().setProperty("javascript.useProxyForSameDomain", "true");	
            }

			G.getOSInfo();
			G.print("Ask fontsize "+FontManager.defaultFontSize," get ",SystemFont.getFontSize(SystemFont.getGlobalDefaultFont()));
			G.print(Component.getHierarchy(MasterForm.getMasterPanel()));
			G.print("\n");
			G.print(Component.getHierarchy(MasterForm.getMasterForm().getTitleBar()));
			G.print("\n");
	    	//G.print(G.getPackages());
	    	G.putGlobal(RELEASEHOST,serverName);
	    	G.putGlobal(SERVERNAME,serverName);
	    	String lang=prefs.get(langKey,"english"); 
			if(lang!=null) { G.putGlobal(G.LANGUAGE,lang); }
	    	Http.setHostName(serverName);
			boolean offline = G.getBoolean(OFFLINE,false) || G.isTable();
			
	    	G.setOffline(offline);
	    	
	        if(G.getString(VIEWERCLASS,null)==null)
	        {	
			  	do { 
			  		boolean wasOff = G.offline();
			    	
			  		if(G.isJavaScript()) { G.print("Data cache skipped - javascript"); }
			    	else { DataCache.construct(); }
			    	
			  		if(wasOff)
			  		{	
			  			runOffline(serverName);
			  		}
			  		else 
			  		{	
			  			runLogin(serverName); 
			  		}
			  	if(G.offline()==wasOff) { 
			  		// didn't change modes, revert to the default
			  		G.setOffline(offline);
			  	}}
			  	while(G.isCodename1());
	        }
	        else 
	        { 	runLframe();
	    	}
		}
		// main methods cause IOS builds to fail by failing to launch
		public static void runLobby(String [] args)
	     	{	
			UDPService.stop(); 
			VNCService.stopVNCServer();
			JWSApplication app = new JWSApplication();
			try {
				app.runMain(args);
			}
	    	catch (ThreadDeath err) { throw err;}
			catch (Throwable err)
				{
				G.printStackTrace(err);
				Http.postError("JWSApplication","Unexpected error",err);
				}
			finally
			{
			UDPService.stop();
			VNCService.stopVNCServer();
			SoundManager.stop();
			}

	     	}
			

}
