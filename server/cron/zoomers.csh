#!/bin/csh
#
# check for zoomers and save previous rankings
# this script is designed to be run exactly twice a day
#
~/cron/dtest.csh $0 60
set v = $status
if ( $v == 0 ) then
echo "running zoomers"
cd ~/www/cgi-bin/
/usr/bin/perl zoomers.pl
cd ~/www/cgi-bin/tlib
/usr/bin/perl set-time-correction.pl
endif


