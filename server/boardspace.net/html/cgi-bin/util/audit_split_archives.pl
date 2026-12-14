#!/usr/bin/perl
#
# audit_split_archives.pl [options] gamedir ...
#
# Each gamedir is a game directory's path, or its number (the variation
# table's directory_index), or the name or code of a game kept in it (Hive,
# HV); numbers and game names are looked up in the database.  An argument
# that names an existing directory, or contains a slash, is a path.
#
# Each game belongs in exactly one archive, chosen from the archive names
# and the GMT date in the game name (name-yyyy-mm-dd-hhmm.sgf): the first
# archive, in date order, whose name date is on or after the game's date.
# Archives with the same date are ordered by their sequence letter, so a
# day split between two archives belongs to the earlier one.  Archives don't
# span months: a game found in an archive of a later month, or a loose game
# from a month that a later month's archive has closed, belongs in the archive
# named for its month's last day (games-May-31-2026, games-Feb-29-2024),
# made if need be, and is at home there.  So the first archive of a month or
# of a year holds nothing from before it.
#
# The zip archives (gamedir/archive-yyyy/games-Mon-D-yyyy[seq].zip) and the
# directory archives of individual game files (gamedir/games-Mon-D-yyyy[seq]/)
# are separate universes: each is audited and repaired against its own set of
# archive names, and a game appearing in both is normal.  Loose .sgf files in
# gamedir that already have an archive in either universe are reported too.
#
# options:
#   --repair        move misplaced games into the archive they belong in,
#                   within their own universe.  A loose game is added to its
#                   archive in each universe, and removed only when both
#                   universes have it; if one has no archive for it yet,
#                   it stays loose for the next savegames run.
#                   Each repair is made on copies of the two archives involved
#                   (name.repair); the copies replace the originals only if
#                   together they hold exactly the same games and contents.
#                   Without --repair, nothing is changed.
#   --mirror=dir    directory holding hard links to the archive zips
#                   (savegames' $web_mirror).  Links to any zip that is changed
#                   are renewed, since rewriting a zip breaks them.  Without
#                   --mirror, zips that had a hard link are listed instead.
#   --all           also audit every directory listed by
#                   "perl database_info.pl op=savegames"; needs --tlib
#   --tlib=dir      directory containing database_info.pl
#   --verbose       list each misplaced game
#
# A zip entry with no name (some old archives have one) can't be written back
# by Archive::Zip, so its zip can't be repaired.  --repair first names such
# entries from the game name recorded inside them (GN[...] plus .sgf), again
# on a checked copy; an entry whose recorded name is missing, or already used
# by a different game in the zip, is reported and its zip left alone.
#
# Runs on Unix and Windows; needs only Perl and Archive::Zip (included in
# Strawberry Perl; libarchive-zip-perl on Debian).  Paths may use / or \.
#
use strict;
use warnings;
use Getopt::Long;
use File::Basename;
use Cwd ();
use File::Temp qw(tempdir);
use File::Compare;
use File::Copy;
use File::Path qw(make_path);
use Compress::Zlib qw(crc32);
use File::Glob ':bsd_glob';		# glob that allows spaces in paths
use Archive::Zip qw(:ERROR_CODES :CONSTANTS);

my $repair = 0;
my $mirror = '';
my $all = 0;
my $tlib = '';
my $verbose = 0;

GetOptions('repair' => \$repair,
	'mirror=s' => \$mirror,
	'all' => \$all,
	'tlib=s' => \$tlib,
	'verbose' => \$verbose)
	or die "usage: $0 [--repair] [--mirror=dir] [--all --tlib=dir] [--verbose] gamedir-or-number ...\n";

my $zipError = '';
Archive::Zip::setErrorHandler(sub { $zipError = join('', @_); chomp($zipError); });

my %MonthNumber = (Jan => 1, Feb => 2, Mar => 3, Apr => 4, May => 5, Jun => 6,
	Jul => 7, Aug => 8, Sep => 9, Oct => 10, Nov => 11, Dec => 12);

my @dirs = map { resolveArgument($_) } @ARGV;
$mirror = cleanPath($mirror) if $mirror;
if ($all)
{
	$tlib or die "--all needs --tlib\n";
	chdir($tlib) or die "can't cd to $tlib: $!\n";
	my @data = split(' ', `"$^X" database_info.pl op=savegames`);
	while (@data)
	{
		my $dir = shift(@data);
		shift(@data);		# key, not needed
		push(@dirs, cleanPath($dir));
	}
}
@dirs or die "no directories to audit\n";

my $totalSplitDays = 0;
my $totalMisplaced = 0;
my $totalMoved = 0;
my $totalAhead = 0;
my $totalProblems = 0;

foreach my $dir (@dirs)
{
	auditDirectory($dir);
}

print "\n$totalSplitDays days with misplaced games, $totalMisplaced misplaced games";
print ", $totalMoved moved" if $repair;
print ", $totalAhead days after the newest archive" if $totalAhead;
print ", $totalProblems problems" if $totalProblems;
print "\n";
exit($totalProblems ? 1 : 0);

# an argument is a game directory's path, or its number (variation.directory_index),
# which is looked up in the database
sub resolveArgument
{
	my ($arg) = @_;
	return cleanPath($arg) if -d $arg || $arg =~ m|[/\\]|;
	# a directory number or game name: archive_summary.pl, beside this script,
	# knows the database
	my $summary = dirname(Cwd::abs_path(__FILE__)) . "/archive_summary.pl";
	open(my $p, '-|', $^X, $summary, '--path', $arg) or die "can't run $summary: $!\n";
	my $path = <$p>;
	close($p);
	($? == 0 && defined($path)) or die "can't find game directory $arg\n";
	chomp($path);
	return cleanPath($path);
}

# forward slashes and no trailing slash, so paths from Windows and Unix look alike
sub cleanPath
{
	my ($path) = @_;
	$path =~ s|\\|/|g;
	$path =~ s|(?<=.)/+$||;
	return $path;
}

sub problem
{
	my ($message) = @_;
	print "  ** $message\n";
	$totalProblems++;
	return 0;
}

# "1 game", "14 games", "31 loose games"
sub gameCount
{
	my ($n, $adjective) = @_;
	return "$n " . ($adjective ? "$adjective " : '') . ($n == 1 ? 'game' : 'games');
}

# day yyyy-mm-dd from a game name, or undef
sub gameDay
{
	my ($name) = @_;
	return ($name =~ /-(\d{4}-\d\d-\d\d)-\d{4}\.sgf$/) ? $1 : undef;
}

# sort key for an archive, by the date and sequence letter in its name, or undef
sub archiveKey
{
	my ($name) = @_;
	if ($name =~ /^games-(\w{3})-(\d+)([a-z]?)-(\d{4})$/ && $MonthNumber{$1})
	{
		return sprintf("%04d-%02d-%02d%s", $4, $MonthNumber{$1}, $2, $3);
	}
	return undef;
}

sub byArchive { (archiveKey($a) // '') cmp (archiveKey($b) // '') }

# the last day of a day's month, yyyy-mm-dd
sub monthEnd
{
	my ($day) = @_;
	my ($y, $m) = $day =~ /^(\d{4})-(\d\d)/;
	my @days = (31, 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31);
	my $last = $days[$m - 1];
	$last = 29 if $m == 2 && ($y % 4 == 0 && ($y % 100 != 0 || $y % 400 == 0));
	return sprintf("%04d-%02d-%02d", $y, $m, $last);
}

# the archive named for the last day of a day's month, games-Nov-30-2022
sub monthEndArchive
{
	my ($day) = @_;
	my ($y, $m, $d) = monthEnd($day) =~ /^(\d{4})-(\d\d)-(\d\d)$/;
	my @months = qw(Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec);
	return "games-$months[$m - 1]-" . ($d + 0) . "-$y";
}

# true if some archive is dated after the day's month: the month is closed
sub monthClosed
{
	my ($day, $ordered) = @_;
	my $end = monthEnd($day);
	return scalar(grep { substr(archiveKey($_), 0, 10) gt $end } @$ordered);
}

# the archive named for the last day of a day's month; if it isn't in the
# universe it is added, marked new, and made only if games are moved into it
sub monthEndTarget
{
	my ($u, $day, $ordered) = @_;
	my $name = monthEndArchive($day);
	if (!$u->{archive}{$name})
	{
		my $year = substr($day, 0, 4);
		$u->{archive}{$name} = {
			path => $u->{kind} eq 'zip' ? "$u->{dir}/archive-$year/$name.zip" : "$u->{dir}/$name",
			has => {}, links => 1, new => 1 };
		@$ordered = sort byArchive keys %{$u->{archive}};
	}
	return $name;
}

# where a day's games in source (an archive, or '' for loose) belong:
#  - from an archive of a later month, or loose in a closed month: the
#    month-end archive
#  - in the month-end archive: there
#  - otherwise the first archive of the month dated on or after the day,
#    or the month-end archive if there is none and the month is closed
# undef if the games have no archive yet
sub destination
{
	my ($u, $day, $source, $ordered) = @_;
	my $month = substr($day, 0, 7);
	my $closed = monthClosed($day, $ordered);
	if ($source eq '')
	{
		return monthEndTarget($u, $day, $ordered) if $closed;
	}
	else
	{
		my $sourceMonth = substr(archiveKey($source), 0, 7);
		return monthEndTarget($u, $day, $ordered) if $sourceMonth gt $month;
		return $source if $source eq monthEndArchive($day);
	}
	foreach my $name (@$ordered)
	{
		my $key = archiveKey($name);
		return $name if substr($key, 0, 7) eq $month && substr($key, 0, 10) ge $day;
	}
	return $closed ? monthEndTarget($u, $day, $ordered) : undef;
}

# the files in a folder, not counting dotfiles such as .archive-summary
sub folderEntries
{
	my ($folder) = @_;
	return grep { !/^\./ } allFolderEntries($folder);
}

# all the files in a folder, dotfiles included
sub allFolderEntries
{
	my ($folder) = @_;
	opendir(my $dh, $folder) or return ();
	my @entries = grep { -f "$folder/$_" } readdir($dh);
	closedir($dh);
	return @entries;
}

sub readZip
{
	my ($zip) = @_;
	my $z = Archive::Zip->new();
	return $z if $z->read($zip) == AZ_OK;
	return problem("can't read $zip: $zipError") || undef;
}

sub zipEntries
{
	my ($zip) = @_;
	my $z = readZip($zip) or return ();
	return map { memberName($_) } grep { !$_->isDirectory() } $z->members();
}

# a member's name as bytes.  Names flagged as UTF-8 in the zip come back from
# Archive::Zip as characters; readdir gives bytes, so use bytes everywhere.
sub memberName
{
	my ($member) = @_;
	my $name = $member->fileName();
	utf8::encode($name) if utf8::is_utf8($name);
	return $name;
}

sub findMember
{
	my ($z, $name) = @_;
	foreach my $member ($z->members())
	{
		return $member if memberName($member) eq $name;
	}
	return undef;
}

# add files ({ name => path }) to a zip and remove names from it, writing a
# new file in place of the old.  A zip left with no games is deleted.
# Returns 'empty' when deleted, 1 when rewritten, 0 on failure.
sub updateZip
{
	my ($zip, $add, $remove) = @_;
	my $z = readZip($zip) or return 0;
	foreach my $name (@$remove)
	{
		my $member = findMember($z, $name)
			or return problem("$name is not in $zip");
		$z->removeMember($member);
	}
	foreach my $name (sort keys %$add)
	{
		my $member = $z->addFile($add->{$name}, $name)
			or return problem("can't add $add->{$name} to $zip: $zipError");
		$member->desiredCompressionMethod(COMPRESSION_DEFLATED);
		# a non-ASCII name that is valid UTF-8 is flagged as such, as zip does;
		# Archive::Zip then wants the name as characters
		my $chars = $name;
		if ($name =~ /[^\x00-\x7f]/ && utf8::decode($chars))
		{
			$member->fileName($chars);
			$member->{bitFlag} |= 0x800;
		}
	}
	if (!grep { !$_->isDirectory() } $z->members())
	{
		undef $z;
		unlink($zip) or return problem("can't remove $zip: $!");
		return 'empty';
	}
	# write beside the old file, then replace it; the old one must be closed
	# first, since Windows won't replace a file that is open
	my $new = "$zip.new";
	if ($z->writeToFileNamed($new) != AZ_OK)
	{
		unlink($new);
		return problem("can't write $new: $zipError");
	}
	undef $z;
	unlink($zip);
	rename($new, $zip) or return problem("can't replace $zip with $new: $!");
	return 1;
}

#
# a universe is { kind => 'zip' or 'directory', archive => { name => { path, has => { game => 1 } } } }
#
sub zipUniverse
{
	my ($dir) = @_;
	my %paths;		# archive name => [zip paths]
	foreach my $zip (glob("$dir/archive-*/games-*.zip"))
	{
		my $name = basename($zip, '.zip');
		if (!defined(archiveKey($name)))
		{
			problem("$zip: unrecognized archive name, skipped");
			next;
		}
		push(@{$paths{$name}}, $zip);
	}
	my %archive;
	foreach my $name (sort byArchive keys %paths)
	{
		my $zip = placeZip($dir, $name, $paths{$name}) or next;
		# links: how many names the zip has, so a broken mirror link can be noticed
		$archive{$name} = { path => $zip, links => (stat($zip))[3] || 1,
			has => { map { $_ => 1 } zipEntries($zip) } };
	}
	return { kind => 'zip', dir => $dir, archive => \%archive };
}

# a zip belongs in the archive-yyyy directory for the year in its name.
# Given every copy of a zip found, return the one to use, or undef.
# Identical copies in other archive directories are duplicates; a single
# copy in the wrong directory is misplaced.  --repair deletes the duplicates
# and moves a misplaced zip; copies that differ are left alone and reported.
sub placeZip
{
	my ($dir, $name, $paths) = @_;
	my $year = substr(archiveKey($name), 0, 4);
	my $home = "$dir/archive-$year/$name.zip";
	my ($keep) = grep { $_ eq $home } @$paths;
	$keep = $paths->[0] unless defined($keep);
	my @others = grep { $_ ne $keep } @$paths;
	my @different = grep { compare($_, $keep) != 0 } @others;
	if (@different)
	{
		problem("$name.zip has copies that differ, skipped:");
		foreach my $zip ($keep, @different)
		{
			print "    $zip (", (-s $zip), " bytes, ", gameCount(scalar(zipEntries($zip))), ")\n";
		}
		return undef;
	}
	foreach my $dup (@others)
	{
		print "  zip: $name.zip in ", basename(dirname($dup)), " is a duplicate of the one in ",
			basename(dirname($keep)), ($repair ? ", deleted" : ''), "\n";
		$totalMisplaced++;
		if ($repair)
		{
			unlink($dup) or problem("can't delete $dup: $!");
		}
	}
	if ($keep ne $home)
	{
		print "  zip: $name.zip is in ", basename(dirname($keep)), " instead of archive-$year",
			($repair ? ", moved" : ''), "\n";
		$totalMisplaced++;
		if ($repair)
		{
			make_path(dirname($home));
			rename($keep, $home) or return problem("can't move $keep to $home: $!") || $keep;
			$keep = $home;
		}
	}
	return $keep;
}

sub directoryUniverse
{
	my ($dir) = @_;
	my %archive;
	foreach my $folder (glob("$dir/games-*"))
	{
		next unless -d $folder;
		my $name = basename($folder);
		if (!defined(archiveKey($name)))
		{
			problem("$folder: unrecognized archive name, skipped");
			next;
		}
		$archive{$name} = { path => $folder, has => { map { $_ => 1 } folderEntries($folder) } };
	}
	return { kind => 'directory', dir => $dir, archive => \%archive };
}

# copies of games from an archive, as { game => file path }; zip members are
# extracted into $tmp
sub fetchGames
{
	my ($u, $name, $games, $tmp) = @_;
	my $ar = $u->{archive}{$name};
	my %path;
	return \%path unless @$games;
	if ($u->{kind} eq 'directory')
	{
		$path{$_} = "$ar->{path}/$_" foreach @$games;
		return \%path;
	}
	my $z = readZip($ar->{path}) or return \%path;
	make_path($tmp);
	my $n = 0;
	foreach my $game (@$games)
	{
		# numbered files, so names the file system can't hold don't matter
		my $file = "$tmp/" . $n++;
		my $member = findMember($z, $game);
		if ($member && $z->extractMember($member, $file) == AZ_OK)
		{
			$path{$game} = $file;
		}
		else
		{
			problem("can't extract $game from $ar->{path}: $zipError");
		}
	}
	return \%path;
}

#
# Repairs are made on working copies of the two archives involved (the
# original name plus ".repair").  The copies are checked against the
# originals, and replace them only if they hold exactly the same set of
# games and contents.
#

# the working copy of an archive; any copy left by an interrupted run is replaced
sub copyArchive
{
	my ($u, $name) = @_;
	my $path = $u->{archive}{$name}{path};
	my $copy = "$path.repair";
	if ($u->{kind} eq 'zip')
	{
		unlink($copy) if -e $copy;
		if (!-e $path)
		{	# a new archive starts empty
			make_path(dirname($path));
			Archive::Zip->new()->writeToFileNamed($copy) == AZ_OK
				or return problem("can't make $copy: $zipError");
			return $copy;
		}
		copy($path, $copy) or return problem("can't copy $path to $copy: $!");
		return $copy;
	}
	removeFlatDir($copy) if -e $copy;
	mkdir($copy) or return problem("can't make $copy: $!");
	return $copy unless -e $path;		# a new archive starts empty
	# dotfiles too, so the directory's .archive-summary stays with it
	foreach my $game (allFolderEntries($path))
	{
		copy("$path/$game", "$copy/$game") or return problem("can't copy $path/$game to $copy: $!");
	}
	return $copy;
}

# remove a directory archive (or a copy of one); they hold only files
sub removeFlatDir
{
	my ($path) = @_;
	unlink("$path/$_") foreach allFolderEntries($path);
	rmdir($path);
}

sub discardCopy
{
	my ($u, $copy) = @_;
	return unless defined($copy) && -e $copy;
	if ($u->{kind} eq 'zip') { unlink($copy); } else { removeFlatDir($copy); }
	problem("can't remove $copy, delete it by hand") if -e $copy;
}

# add files ({ game => path }) to the working copy of an archive
sub addToCopy
{
	my ($u, $copy, $files) = @_;
	if ($u->{kind} eq 'zip')
	{
		return updateZip($copy, $files, []);
	}
	foreach my $game (sort keys %$files)
	{
		copy($files->{$game}, "$copy/$game") or return problem("can't copy $game to $copy: $!");
	}
	return 1;
}

# remove games from the working copy of an archive
sub removeFromCopy
{
	my ($u, $copy, $games) = @_;
	if ($u->{kind} eq 'zip')
	{
		return updateZip($copy, {}, $games);	# deletes the copy if nothing is left
	}
	foreach my $game (@$games)
	{
		unlink("$copy/$game") or return problem("can't remove $copy/$game: $!");
	}
	return 1;
}

# { "game crc" => 1 } for an archive, computed from the actual contents so
# a damaged copy is caught; a missing archive is empty
sub contentSums
{
	my ($u, $path) = @_;
	my %sums;
	return \%sums unless defined($path) && -e $path;
	if ($u->{kind} eq 'zip')
	{
		my $z = readZip($path) or return undef;
		foreach my $member (grep { !$_->isDirectory() } $z->members())
		{
			my ($data, $status) = $member->contents();
			$status == AZ_OK or return problem("can't read " . memberName($member) . " in $path");
			$sums{memberName($member) . " " . sprintf("%08x", crc32($data))} = 1;
		}
		return \%sums;
	}
	foreach my $game (folderEntries($path))
	{
		my $sum = fileSum("$path/$game");
		return undef unless defined($sum);
		$sums{"$game $sum"} = 1;
	}
	return \%sums;
}

sub fileSum
{
	my ($file) = @_;
	open(my $fh, '<:raw', $file) or return problem("can't read $file: $!") || undef;
	local $/;
	my $data = <$fh>;
	close($fh);
	return sprintf("%08x", crc32($data));
}

# replace an archive with its checked working copy; a copy with no games
# means the archive is removed
sub commitCopy
{
	my ($u, $name, $copy, $changed) = @_;
	my $ar = $u->{archive}{$name};
	my $path = $ar->{path};
	my $empty = !-e $copy || ($u->{kind} eq 'directory' && !folderEntries($copy));
	my $zip = $u->{kind} eq 'zip';
	$changed->{$name} = 1 if $zip;
	if ($empty && $zip)
	{	# an empty zip stays until the universe is done, since later
		# games may still belong in it; removeEmptyArchives deletes it
		discardCopy($u, $copy);
		Archive::Zip->new()->writeToFileNamed($copy) == AZ_OK
			or return problem("can't make $copy: $zipError");
	}
	if (!-e $path)
	{	# a new archive
		rename($copy, $path) or return problem("can't rename $copy to $path: $!");
		print "  $u->{kind} $name made\n";
		return 1;
	}
	# set the original aside, put the copy in its place, and only then delete
	# the original, so a failure leaves one or the other intact
	my $old = "$path.old";
	discardCopy($u, $old);
	rename($path, $old) or return problem("can't rename $path to $old: $!");
	if (!rename($copy, $path))
	{
		rename($old, $path);
		return problem("can't rename $copy to $path: $!");
	}
	discardCopy($u, $old);
	return 1;
}

sub auditDirectory
{
	my ($dir) = @_;
	unless (-d $dir)
	{
		problem("$dir is not a directory");
		return;
	}
	print "auditing $dir\n";

	my %loose = map { $_ => 1 } grep { defined(gameDay($_)) } folderEntries($dir);
	my %looseFailed;	# loose games that couldn't be placed in some universe
	my %looseMisplaced;	# loose games that belong in some archive

	my $zips = zipUniverse($dir);
	my $mirrorLinks = $repair && $mirror ? findMirrorLinks($zips) : {};
	my %changed;		# zip archives that were rewritten
	nameUnnamedEntries($zips, \%changed);

	auditUniverse($dir, $zips, \%loose, \%looseMisplaced, \%looseFailed, \%changed);
	auditUniverse($dir, directoryUniverse($dir), \%loose, \%looseMisplaced, \%looseFailed, {});

	if ($repair)
	{
		# loose games now in every archive they belong in
		foreach my $game (sort keys %looseMisplaced)
		{
			next if $looseFailed{$game};
			unlink("$dir/$game") or problem("can't remove $dir/$game: $!");
		}
		renewMirrorLinks($zips, \%changed, $mirrorLinks);
	}
}

sub auditUniverse
{
	my ($dir, $u, $loose, $looseMisplaced, $looseFailed, $changed) = @_;
	my $kind = $u->{kind};

	# where each day's games are: $where{day}{source} = { game => 1 }
	# source is an archive name, or '' for loose games in $dir
	my %where;
	foreach my $name (keys %{$u->{archive}})
	{
		foreach my $game (keys %{$u->{archive}{$name}{has}})
		{
			my $day = gameDay($game);
			$where{$day}{$name}{$game} = 1 if defined($day);
		}
	}
	$where{gameDay($_)}{''}{$_} = 1 foreach keys %$loose;

	# archives in order; a day belongs to the first one dated on or after it
	my @ordered = sort byArchive keys %{$u->{archive}};
	# a universe with no archives at all (directory archives all moved away
	# by move-old-games) doesn't keep loose games from being removed
	my $noArchives = !@ordered;

	foreach my $day (sort keys %where)
	{
		my $counted = 0;
		foreach my $source (sort byArchive keys %{$where{$day}})
		{
			my @games = sort keys %{$where{$day}{$source}};
			my $n = scalar(@games);
			my $target = destination($u, $day, $source, \@ordered);
			if (!defined($target))
			{	# no archive for these yet; the next savegames run will make one
				if ($source eq '')
				{	# loose games with no archive in this universe must stay loose
					if (!$noArchives) { $looseFailed->{$_} = 1 foreach @games; }
				}
				else
				{
					print "  $kind: ", gameCount($n), " from $day in $source, after the newest archive\n";
					$totalAhead++;
				}
				next;
			}
			next if $target eq $source;

			$totalSplitDays++ unless $counted++;
			$totalMisplaced += $n;
			my $where = $target . (-e $u->{archive}{$target}{path} ? '' : ' (new)');
			print "  $kind: ", ($source eq ''
				? gameCount($n, 'loose') . " from $day belong" . ($n == 1 ? 's' : '') . " in $where\n"
				: gameCount($n) . " from $day in $source belong" . ($n == 1 ? 's' : '') . " in $where\n");
			$looseMisplaced->{$_} = 1 foreach ($source eq '' ? @games : ());
			if ($verbose)
			{
				print "    $_\n" foreach @games;
			}
			if ($repair)
			{
				moveGames($dir, $u, $source, $target, \@games, $changed, $looseFailed);
			}
		}
	}
	removeEmptyArchives($u, $changed) if $repair;
}

# the game name recorded inside a game record, as a file name:
# GN[MU-Dumbot-Pizsi-2017-04-12-1244] gives MU-Dumbot-Pizsi-2017-04-12-1244.sgf
sub recordedName
{
	my ($data) = @_;
	return ($data =~ /GN\[([^\]\r\n\/\\]+)\]/) ? "$1.sgf" : undef;
}

# find zips with entries that have no name.  With --repair, name them from the
# game name recorded inside, on a checked copy; otherwise, or if that can't
# be done, report them and mark the zip so no games are moved in or out of it.
sub nameUnnamedEntries
{
	my ($zips, $changed) = @_;
	foreach my $name (sort byArchive keys %{$zips->{archive}})
	{
		my $ar = $zips->{archive}{$name};
		next unless $ar->{has}{''};
		my $zip = $ar->{path};
		my $z = readZip($zip) or next;
		my @unnamed = grep { !$_->isDirectory() && memberName($_) eq '' } $z->members();
		my %named = map { memberName($_) => $_ } grep { memberName($_) ne '' } $z->members();
		# what each unnamed entry should become: a name, or '' to drop a duplicate
		my @plan;
		my $ok = 1;
		foreach my $member (@unnamed)
		{
			my ($data, $status) = $member->contents();
			my $game = $status == AZ_OK ? recordedName($data) : undef;
			if (!defined($game))
			{
				problem("$zip has an entry with no name and no recorded game name, left alone");
				$ok = 0;
			}
			elsif ($named{$game})
			{
				my ($theirs) = $named{$game}->contents();
				if ($theirs eq $data) { push(@plan, [$member, '']); }
				else
				{
					problem("$zip has an entry with no name whose recorded name $game is used by a different game, left alone");
					$ok = 0;
				}
			}
			else
			{
				push(@plan, [$member, $game]);
				$named{$game} = $member;
			}
		}
		undef $z;
		if (!$repair || !$ok)
		{
			print "  zip: $name.zip has ", gameCount(scalar(@unnamed)), " with no name",
				($ok ? ", to be named " . join(', ', map { $_->[1] || 'dropped as a duplicate' } @plan) : ''), "\n";
			$ar->{unnamed} = 1;
			$totalProblems++ if $repair;
			next;
		}
		if (nameEntries($zips, $name, \@plan, $changed))
		{
			print "  zip: $name.zip: named ", join(', ', grep { $_ ne '' } map { $_->[1] } @plan), "\n";
			$ar->{has} = { map { $_ => 1 } zipEntries($zip) };
		}
		else
		{
			$ar->{unnamed} = 1;
		}
	}
}

# apply a naming plan to a copy of a zip, check that the copy holds exactly
# the same contents under the planned names, and replace the original with it
sub nameEntries
{
	my ($zips, $name, $plan, $changed) = @_;
	my $zip = $zips->{archive}{$name}{path};
	my $copy = copyArchive($zips, $name) or return 0;
	my $z = readZip($copy) or return 0;
	my @unnamed = grep { !$_->isDirectory() && memberName($_) eq '' } $z->members();
	for (my $i = 0; $i < @unnamed; $i++)
	{
		my $game = $plan->[$i][1];
		if ($game eq '')
		{
			$z->removeMember($unnamed[$i]);
			next;
		}
		my $chars = $game;
		if ($game =~ /[^\x00-\x7f]/ && utf8::decode($chars))
		{
			$unnamed[$i]->fileName($chars);
			$unnamed[$i]->{bitFlag} |= 0x800;
		}
		else
		{
			$unnamed[$i]->fileName($game);
		}
	}
	my $new = "$copy.new";
	if ($z->writeToFileNamed($new) != AZ_OK)
	{
		unlink($new);
		discardCopy($zips, $copy);
		return problem("can't write $new: $zipError");
	}
	undef $z;
	unlink($copy);
	rename($new, $copy) or (discardCopy($zips, $copy), return problem("can't rename $new: $!"));

	# the original's contents, with its unnamed entries under their planned names
	my %expect;
	my $orig = readZip($zip) or (discardCopy($zips, $copy), return 0);
	my $i = 0;
	foreach my $member (grep { !$_->isDirectory() } $orig->members())
	{
		my ($data) = $member->contents();
		my $n = memberName($member);
		if ($n eq '') { $n = $plan->[$i++][1]; next if $n eq ''; }
		$expect{$n . " " . sprintf("%08x", crc32($data))} = 1;
	}
	undef $orig;
	my $after = contentSums($zips, $copy);
	my @lost = $after ? grep { !$after->{$_} } sort keys %expect : ('(unreadable copy)');
	my @gained = $after ? grep { !$expect{$_} } sort keys %$after : ();
	if (@lost || @gained)
	{
		discardCopy($zips, $copy);
		return problem("named copy of $zip doesn't match the original, original kept");
	}
	return commitCopy($zips, $name, $copy, $changed);
}

# archives emptied by the repairs; kept until now because the rule for which
# archive a game belongs in depends on the whole set of archive names
sub removeEmptyArchives
{
	my ($u, $changed) = @_;
	foreach my $name (sort byArchive keys %{$u->{archive}})
	{
		my $path = $u->{archive}{$name}{path};
		next unless -e $path && !%{$u->{archive}{$name}{has}};
		if ($u->{kind} eq 'zip')
		{
			next if zipEntries($path);
			unlink($path) or (problem("can't remove $path: $!"), next);
			$changed->{$name} = 1;
		}
		else
		{
			next if folderEntries($path);
			removeFlatDir($path);
			-e $path and (problem("can't remove $path: $!"), next);
		}
		print "  $u->{kind} $name is now empty, removed\n";
	}
}

# move games from source (an archive name, or '' for loose files) into the
# target archive of the same universe.  A game the target already has is
# dropped from the source if identical, otherwise left alone and reported.
# The work is done on copies of the two archives, which replace the originals
# only if together they hold the same games and contents as the originals.
# Loose files are only copied; auditDirectory removes them once every
# universe has them.
sub moveGames
{
	my ($dir, $u, $source, $target, $games, $changed, $looseFailed) = @_;
	foreach my $name ($source, $target)
	{
		next unless $name ne '' && $u->{archive}{$name}{unnamed};
		print "    not moved: $name.zip has entries with no name\n";
		$looseFailed->{$_} = 1 foreach @$games;
		return;
	}
	my $tmp = tempdir(CLEANUP => 1);
	my $have = $source eq ''
		? { map { $_ => "$dir/$_" } @$games }
		: fetchGames($u, $source, $games, "$tmp/s");
	my @already = grep { $u->{archive}{$target}{has}{$_} } @$games;
	my $theirs = fetchGames($u, $target, \@already, "$tmp/t");
	my %add;		# games to add to the target
	my @remove;		# games to remove from the source

	foreach my $game (@$games)
	{
		if (!$have->{$game} || ($u->{archive}{$target}{has}{$game} && !$theirs->{$game}))
		{
			$looseFailed->{$game} = 1;	# couldn't be fetched, already reported
		}
		elsif (!$theirs->{$game})
		{
			$add{$game} = $have->{$game};
			push(@remove, $game);
		}
		elsif (compare($have->{$game}, $theirs->{$game}) == 0)
		{
			push(@remove, $game);		# duplicate, just drop it
		}
		else
		{
			problem("$game differs from the copy in $u->{kind} $target, left in place");
			$looseFailed->{$game} = 1;
		}
	}
	return unless @remove;

	# what the two archives hold now; loose games count as part of the source
	my $targetPath = $u->{archive}{$target}{path};
	my $sourcePath = $source eq '' ? undef : $u->{archive}{$source}{path};
	my $before = contentSums($u, $targetPath);
	my $sourceSums = $source eq ''
		? { map { my $sum = fileSum("$dir/$_"); defined($sum) ? ("$_ $sum" => 1) : () } @$games }
		: contentSums($u, $sourcePath);
	if (!$before || !$sourceSums)
	{
		$looseFailed->{$_} = 1 foreach @remove;
		return;
	}
	%$before = (%$before, %$sourceSums);

	# make the changes on copies
	my $targetCopy = %add ? copyArchive($u, $target) : undef;
	my $sourceCopy = $source eq '' ? undef : copyArchive($u, $source);
	my $ok = (!%add || ($targetCopy && addToCopy($u, $targetCopy, \%add)))
		&& ($source eq '' || ($sourceCopy && removeFromCopy($u, $sourceCopy, \@remove)));

	# the copies, with the loose files still in place, must hold the same as before
	if ($ok)
	{
		my $after = contentSums($u, %add ? $targetCopy : $targetPath);
		my $sourceAfter = $source eq '' ? $sourceSums : contentSums($u, $sourceCopy);
		if (!$after || !$sourceAfter)
		{
			$ok = 0;
		}
		else
		{
			%$after = (%$after, %$sourceAfter);
			my @lost = grep { !$after->{$_} } sort keys %$before;
			my @gained = grep { !$before->{$_} } sort keys %$after;
			if (@lost || @gained)
			{
				problem("repaired copies of $u->{kind} " . ($source eq '' ? 'loose games' : $source)
					. " and $target don't match the originals"
					. " (" . scalar(@lost) . " lost, " . scalar(@gained) . " gained), originals kept");
				print "    lost: $_\n" foreach @lost;
				print "    gained: $_\n" foreach @gained;
				$ok = 0;
			}
		}
	}

	if (!$ok)
	{
		discardCopy($u, $targetCopy);
		discardCopy($u, $sourceCopy);
		$looseFailed->{$_} = 1 foreach @remove;
		return;
	}

	# replace the originals
	if (%add)
	{
		if (!commitCopy($u, $target, $targetCopy, $changed))
		{
			discardCopy($u, $sourceCopy);
			$looseFailed->{$_} = 1 foreach @remove;
			return;
		}
		$u->{archive}{$target}{has}{$_} = 1 foreach keys %add;
	}
	if ($source ne '')
	{
		commitCopy($u, $source, $sourceCopy, $changed) or return;
		delete $u->{archive}{$source}{has}{$_} foreach @remove;
	}
	$totalMoved += scalar(@remove);
}

# map each zip archive name to the files in the mirror directory that are hard links to it
sub findMirrorLinks
{
	my ($zips) = @_;
	my %byInode;
	foreach my $name (keys %{$zips->{archive}})
	{
		my @st = stat($zips->{archive}{$name}{path}) or next;
		if (!$st[1])
		{	# this Perl gives no inode numbers (older Windows Perls)
			problem("can't find hard links on this system, mirror links not renewed");
			return {};
		}
		$byInode{"$st[0]:$st[1]"} = $name if $st[3] > 1;
	}
	my %links;
	opendir(my $dh, $mirror) or die "can't read mirror $mirror: $!\n";
	foreach my $file (readdir($dh))
	{
		my @st = stat("$mirror/$file") or next;
		my $name = $byInode{"$st[0]:$st[1]"};
		next unless $name;
		push(@{$links{$name}}, "$mirror/$file");
		# the mirror name is a prefix and the archive name: HV-games-Dec-12-2026.zip
		$links{''} = $1 if !defined($links{''}) && $file =~ /^(.*)\Q$name\E\.zip$/;
	}
	closedir($dh);
	return \%links;	# '' holds the prefix, if any link showed it
}

sub renewMirrorLinks
{
	my ($zips, $changed, $mirrorLinks) = @_;
	foreach my $name (sort byArchive keys %$changed)
	{
		my $zip = $zips->{archive}{$name}{path};
		my $new = $zips->{archive}{$name}{new};
		if (!$mirror)
		{	# only zips that had another name (a mirror link) before they were
			# rewritten, and new zips where other zips have links
			next unless $zips->{archive}{$name}{links} > 1
				|| ($new && grep { ($_->{links} || 0) > 1 } values %{$zips->{archive}});
			print "  note: $zip ", (!-e $zip ? "removed; delete" : $new ? "made; add" : "changed; renew"),
				" its mirror link\n";
			next;
		}
		if ($new && -e $zip)
		{
			if (defined($mirrorLinks->{''}))
			{
				my $link = "$mirror/$mirrorLinks->{''}$name.zip";
				link($zip, $link) or problem("can't link $link: $!");
			}
			else
			{
				print "  note: $zip made; no other mirror links to copy the name from, add its link\n";
			}
			next;
		}
		foreach my $link (@{$mirrorLinks->{$name} || []})
		{
			unlink($link);
			next unless -e $zip;
			link($zip, $link) or problem("can't relink $link: $!");
		}
	}
}
