#!/bin/csh
#set echo
#
# script to watch for low or rapidly declining disk space
#
#set echo
~/cron/dtest.csh $0 10
source ~/www/cgi-bin/include.csh
set alarm = 100000
set rate =  10000
#
set rspace = `df | grep "/dev/v"`
set space = $rspace[4]
set oldspace = 0
if(-e /tmp/oldspace) set oldspace = `cat /tmp/oldspace`
@ decline = $oldspace - $space
set msg = ""
if($space < $alarm) then
 set msg = "Space on home is $space"
endif
echo `date` $rspace
echo `date` $rspace >> $diskspace_log
if($decline > $rate) then
 set msg = "Space on home declined from $oldspace to $rspace"
endif

if("$msg" != "") then
 mail  -s "Disk space low on Boardspace.net"  gamemaster\@boardspace.net << endofline
  $msg
endofline
#else
# mail -s "Disk space ok on Boardspace.net"  gamemaster\@boardspace.net <<EOF
#   all ok, it ran
#EOF
endif
echo $space > /tmp/oldspace








