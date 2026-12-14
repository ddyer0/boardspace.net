#!/usr/bin/perl
#
# archive_summary.pl [options] gamedir ...
#
# Each gamedir is a game directory's path, or its number (the variation
# table's directory_index), or the name or code of a game kept in it (Hive,
# HV); numbers and game names are looked up in the database.  An argument
# that names an existing directory, or contains a slash, is a path.
#
# Checksum summaries of the games in game directories: "name crc" lines,
# sorted by name, one for each distinct name and content (CRC-32).
#
# modes:
#   (default)       print one summary of everything in the game directories:
#                   the zip archives (gamedir/archive-*/*.zip), the files in
#                   every other subdirectory, and loose .sgf files in gamedir
#   --save          write a summary of each top level subdirectory of each
#                   gamedir in that subdirectory, as .archive-summary; the
#                   archive-* subdirectories summarize their zips.  Loose
#                   games in gamedir itself are not summarized.
#   --unsaved       with --save, only for subdirectories that have none yet
#   --verify        compare each subdirectory with its own saved summary: list
#                   the games in the summary that are missing from it (-) or
#                   changed (- and +), and exit 1 if there are any.  Nothing
#                   else is printed; new games are not discrepancies, and
#                   --verbose lists them and a count of matching subdirectories.
#   --verify-moves  after audit_split_archives.pl --repair, which moves games
#                   between subdirectories: compare all the zip archives
#                   together, and all the other subdirectories together, with
#                   their saved summaries, so a game moved within a universe
#                   is not a difference but one lost from either universe is.
#                   Loose games the repair archived count as new.
#   --dbcheck       compare each gamedir with the database: the games recorded
#                   in zertz_gamerecord, mp_gamerecord and sp_gamerecord for the
#                   variations whose directory_index is the gamedir's number.
#                   Each game is counted once however many copies are on disk.
#                   A recorded game anywhere in gamedir counts as on disk, but
#                   only saved games are expected to be recorded: named
#                   name-yyyy-mm-dd-hhmm.sgf, and loose or in archive-yyyy or
#                   games-Mon-D-yyyy; not other subdirectories (scored/, test/)
#                   or files named otherwise.
#                   Reports the recorded games that are in no zip archive,
#                   directory archive or loose file (-), and the games on disk
#                   with no database record (+; games with a guest player and
#                   asynchronous games, A!, normally have none, so they are
#                   only counted), with the first 5 of each (--show).  Always prints a
#                   summary line, starting "all ok:" when there are no
#                   discrepancies; exit 1 if there are any.
#   --path          print each gamedir's path, and do nothing else
#                   (audit_split_archives.pl uses this to look up numbers and games)
#   --missing       --dbcheck one way: only the recorded games that are missing
#                   from the archives and loose files; games with no database
#                   record are not checked
#   --show=n        with --dbcheck or --missing, list the first n of each kind
#                   of discrepancy instead of the first 5 (0 lists none)
#   --verbose       with --verify or --verify-moves, list the new games too;
#                   with --dbcheck, list every discrepancy, not just the first few,
#                   and report directories with no missing games too
#
# options:
#   --locations     default mode: add a third column listing where each copy is
#   --output=file   default mode: write to file instead of standard output
#   --all           also use every directory listed by
#                   "perl database_info.pl op=savegames"; needs --tlib
#   --tlib=dir      directory containing database_info.pl
#
# Runs on Unix and Windows; needs only Perl and Archive::Zip (included in
# Strawberry Perl; libarchive-zip-perl on Debian).  Paths may use / or \.
# Lines always end in a bare newline, so summaries from either system compare.
#
use strict;
use warnings;
use Getopt::Long;
use File::Basename;
use Cwd ();
use Compress::Zlib qw(crc32);
use File::Glob ':bsd_glob';		# glob that allows spaces in paths
use Archive::Zip qw(:ERROR_CODES);

my $SummaryFile = '.archive-summary';

my $save = 0;
my $unsavedOnly = 0;
my $missingOnly = 0;
my $show = 5;			# how many examples of each discrepancy --dbcheck lists
my $verify = 0;
my $verifyMoves = 0;
my $dbcheck = 0;
my $pathOnly = 0;
our $Dbh;		# the database, opened only when needed
our %Origin;	# path => [directory number, 'number' or the game name] for looked up arguments
my $verbose = 0;
my $locations = 0;
my $all = 0;
my $tlib = '';
my $output = '';

GetOptions('save' => \$save,
	'unsaved' => \$unsavedOnly,
	'missing' => \$missingOnly,
	'show=i' => \$show,
	'verify' => \$verify,
	'verify-moves' => \$verifyMoves,
	'dbcheck' => \$dbcheck,
	'path' => \$pathOnly,
	'verbose' => \$verbose,
	'locations' => \$locations,
	'all' => \$all,
	'tlib=s' => \$tlib,
	'output=s' => \$output)
	or die "usage: $0 [--save [--unsaved] | --verify [--verbose] | --verify-moves [--verbose] | --dbcheck [--verbose] | --missing [--verbose] | --show=n | --locations --output=file] [--all --tlib=dir] gamedir-or-number ...\n";
($save + $verify + $verifyMoves + $dbcheck) <= 1 or die "use only one of --save, --verify, --verify-moves and --dbcheck\n";

$dbcheck = 1 if $missingOnly;		# --missing is the one-way --dbcheck
my $zipError = '';
Archive::Zip::setErrorHandler(sub { $zipError = join('', @_); chomp($zipError); });

my @dirs = map { resolveArgument($_) } @ARGV;
if ($pathOnly)
{
	print "$_\n" foreach @dirs;
	&disconnect($Dbh) if $Dbh;
	exit(0);
}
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
@dirs or die "no directories to summarize\n";

my $problems = 0;
my $differences = 0;
my %merged;		# default mode: { "name crc" => { location => 1 } }

foreach my $dir (@dirs)
{
	unless (-d $dir)
	{
		warn "** $dir is not a directory\n";
		$problems++;
		next;
	}
	my $parts = summarizeDirectory($dir, !$save && !$verify && !$verifyMoves);
	if ($dbcheck)
	{
		checkDatabase($dir, $parts);
		next;
	}
	if ($save)
	{
		saveSummaries($dir, $parts);
	}
	elsif ($verify)
	{
		verifySubdirectories($dir, $parts);
	}
	elsif ($verifyMoves)
	{
		verifySummaries($dir, $parts);
	}
	else
	{
		foreach my $part (keys %$parts)
		{
			$merged{$_}{$part eq '' ? 'loose' : $part} = 1 foreach keys %{$parts->{$part}};
		}
	}
}

&disconnect($Dbh) if $Dbh;
if (!$save && !$verify && !$verifyMoves && !$dbcheck)
{
	my $out = \*STDOUT;
	if ($output)
	{
		open($out, '>', $output) or die "can't write $output: $!\n";
	}
	binmode($out);
	foreach my $line (sort keys %merged)
	{
		print $out $line;
		print $out " ", join(',', sort keys %{$merged{$line}}) if $locations;
		print $out "\n";
	}
	close($out) if $output;
}
exit(($problems || $differences) ? 1 : 0);

# an argument is a game directory's path, or its number (variation.directory_index),
# which is looked up in the database
sub resolveArgument
{
	my ($arg) = @_;
	return cleanPath($arg) if -d $arg || $arg =~ m|[/\\]|;
	my ($n, $how) = $arg =~ /^\d+$/ ? ($arg, 'number') : (gameNumber($arg), $arg);
	my $path = cleanPath(directoryPath($n));
	$Origin{$path} = [$n, $how];
	return $path;
}


#
# the database, used only for directory numbers and --dbcheck.  A directory's
# number is variation.directory_index and its path $::webroot plus
# variation.directory; its games are the gamerecord rows for its variations.
#
sub db
{
	return $Dbh if $Dbh;
	my $here = dirname(Cwd::abs_path(__FILE__));
	my ($cgibin) = grep { -e "$_/include.pl" } ($here, "$here/..");
	defined($cgibin) or die "can't find cgi-bin (include.pl) from $here\n";
	$cgibin = Cwd::abs_path($cgibin);
	unshift(@INC, $cgibin);
	require "$cgibin/include.pl";
	require "$cgibin/tlib/gs_db.pl";
	$Dbh = &connect('archive_summary.pl') or die "can't connect to the database\n";
	$Dbh->{RaiseError} = 1;
	$Dbh->{PrintError} = 0;
	return $Dbh;
}

# the path of game directory number n
sub directoryPath
{
	my ($n) = @_;
	my $dirs = db()->selectcol_arrayref(
		'SELECT DISTINCT directory FROM variation WHERE directory_index = ? AND directory IS NOT NULL', undef, $n);
	@$dirs or die "no game directory number $n in the variation table\n";
	@$dirs == 1 or die "game directory number $n has several directories: @$dirs\n";
	return "$::webroot$dirs->[0]";
}

# the directory number of a game, by its name or code.  The first of these
# that matches anything decides: the name exactly, the name in any case, the
# code exactly, the code in any case; so "Y" is the game Y even if Y is also
# another game's code
sub gameNumber
{
	my ($game) = @_;
	my $rows = db()->selectall_arrayref('SELECT name, code, directory_index FROM variation'
		. ' WHERE directory_index IS NOT NULL');
	my @tests = (sub { $_[0] eq $game }, sub { lc($_[0]) eq lc($game) });
	foreach my $column (0, 1)		# name, then code
	{
		foreach my $test (@tests)
		{
			my %numbers = map { $_->[2] => 1 } grep { defined($_->[$column]) && $test->($_->[$column]) } @$rows;
			next unless %numbers;
			keys(%numbers) == 1 or die "game $game is in several directories: " . join(' ', sort keys %numbers) . "\n";
			return (keys %numbers)[0];
		}
	}
	die "no game named $game in the variation table, and no directory $game\n";
}

# the number of the game directory at path, however the path is spelled, or undef
sub directoryNumber
{
	my ($path) = @_;
	my $real = Cwd::abs_path($path);
	foreach my $row (@{db()->selectall_arrayref('SELECT DISTINCT directory_index, directory FROM variation'
		. ' WHERE directory_index IS NOT NULL AND directory IS NOT NULL')})
	{
		my $other = Cwd::abs_path("$::webroot$row->[1]");
		return $row->[0] if defined($real) && defined($other) && $real eq $other;
	}
	return undef;
}

# the games recorded for directory number n: { "gamename.sgf" => "table gmtdate" },
# matching each record's variation to the variations kept in the directory.
# A record's variation is the game's name (the scoring scripts convert codes to
# names), so only names are matched, and exactly: a code such as Yinsh's "Y"
# must not pick up the records of the game named "Y", and MySQL's own
# comparison ignores case.  All three record tables are queried; normally two
# have nothing for these variations.
sub databaseGames
{
	my ($n) = @_;
	my $dbh = db();
	# every variation saved in this directory, which can be several (Hive and its
	# variants): those with its number, and those with the same directory
	my $dirs = $dbh->selectcol_arrayref(
		'SELECT DISTINCT directory FROM variation WHERE directory_index = ? AND directory IS NOT NULL', undef, $n);
	my %names = map { $_ => 1 } grep { defined($_) && $_ ne '' }
		@{$dbh->selectcol_arrayref('SELECT name FROM variation WHERE directory_index = ?', undef, $n)},
		map { @{$dbh->selectcol_arrayref('SELECT name FROM variation WHERE directory = ?', undef, $_)} } @$dirs;
	my %games;
	return \%games unless %names;
	my $in = join(',', map { $dbh->quote($_) } sort keys %names);
	foreach my $table (qw(zertz_gamerecord mp_gamerecord sp_gamerecord))
	{
		my $rows = eval { $dbh->selectall_arrayref(
			"SELECT gamename, gmtdate, variation FROM `$table` WHERE variation IN ($in)") } or next;
		foreach my $row (@$rows)
		{
			my ($name, $date, $variation) = @$row;
			next unless defined($name) && $name ne '' && $names{$variation};
			$name =~ s|.*[/\\]||;
			$name .= '.sgf' unless $name =~ /\.sgf$/i;
			$games{$name} = "$table " . ($date // '');
		}
	}
	return \%games;
}

# forward slashes and no trailing slash, so paths from Windows and Unix look alike
sub cleanPath
{
	my ($path) = @_;
	$path =~ s|\\|/|g;
	$path =~ s|(?<=.)/+$||;
	return $path;
}

# the summary of a game directory in parts: { subdir => { "name crc" => 1 } }
# for each top level subdirectory, plus '' for the loose .sgf files if asked
sub summarizeDirectory
{
	my ($dir, $withLoose) = @_;
	my %parts;
	$parts{''} = folderSums($dir, qr/\.sgf$/) if $withLoose;
	opendir(my $dh, $dir) or (warn("** can't read $dir: $!\n"), $problems++, return \%parts);
	my @subdirs = sort grep { !/^\./ && -d "$dir/$_" } readdir($dh);
	closedir($dh);
	foreach my $subdir (@subdirs)
	{
		if ($subdir =~ /^archive-/)
		{
			my %sums;
			foreach my $zip (glob("$dir/$subdir/*.zip"))
			{
				%sums = (%sums, %{zipSums($zip)});
			}
			$parts{$subdir} = \%sums;
		}
		else
		{
			$parts{$subdir} = folderSums("$dir/$subdir");
		}
	}
	return \%parts;
}

# "name crc" for each entry of a zip, using the CRC-32 the zip records
sub zipSums
{
	my ($zip) = @_;
	my %sums;
	my $z = Archive::Zip->new();
	if ($z->read($zip) != AZ_OK)
	{
		warn "** can't read $zip: $zipError\n";
		$problems++;
		return \%sums;
	}
	foreach my $member ($z->members())
	{
		next if $member->isDirectory();
		my $name = $member->fileName();
		# names flagged as UTF-8 in the zip come back as characters; use the
		# bytes, as readdir gives them, so zip and directory names compare
		utf8::encode($name) if utf8::is_utf8($name);
		$name =~ s|.*/||;
		if ($name eq '')
		{	# an entry with no name (some old archives have one) is listed under the
			# game name recorded inside it, which audit_split_archives.pl --repair gives it
			my ($data, $status) = $member->contents();
			$name = ($status == AZ_OK && $data =~ /GN\[([^\]\r\n\/\\]+)\]/) ? "$1.sgf" : '(no name)';
		}
		$sums{$name . " " . sprintf("%08x", $member->crc32())} = 1;
	}
	return \%sums;
}

# "name crc" for each file in a folder (not dotfiles), optionally only
# names matching $pattern
sub folderSums
{
	my ($folder, $pattern) = @_;
	my %sums;
	opendir(my $dh, $folder) or (warn("** can't read $folder: $!\n"), $problems++, return \%sums);
	foreach my $name (readdir($dh))
	{
		my $file = "$folder/$name";
		next if $name =~ /^\./ || !-f $file;
		next if $pattern && $name !~ $pattern;
		if (open(my $fh, '<:raw', $file))
		{
			local $/;
			my $data = <$fh>;
			close($fh);
			$sums{$name . " " . sprintf("%08x", crc32($data))} = 1;
		}
		else
		{
			warn "** can't read $file: $!\n";
			$problems++;
		}
	}
	closedir($dh);
	return \%sums;
}

sub summaryFile
{
	my ($dir, $part) = @_;
	return "$dir/$part/$SummaryFile";
}

sub saveSummaries
{
	my ($dir, $parts) = @_;
	# summaries kept in gamedir itself by earlier versions
	unlink($_) foreach glob("$dir/$SummaryFile"), glob("$dir/$SummaryFile-*");
	my ($files, $games) = (0, 0);
	foreach my $part (sort keys %$parts)
	{
		my $file = summaryFile($dir, $part);
		next if $unsavedOnly && -e $file;
		open(my $out, '>', $file) or (warn("** can't write $file: $!\n"), $problems++, next);
		binmode($out);
		print $out "$_\n" foreach sort keys %{$parts->{$part}};
		close($out);
		$files++;
		$games += scalar(keys %{$parts->{$part}});
	}
	print "$dir: saved $files summaries, $games games\n";
}

# the saved summaries of a game directory's subdirectories, in the same parts
sub loadSummaries
{
	my ($dir) = @_;
	my %parts;
	opendir(my $dh, $dir) or (warn("** can't read $dir: $!\n"), $problems++, return \%parts);
	my @subdirs = sort grep { !/^\./ && -f summaryFile($dir, $_) } readdir($dh);
	closedir($dh);
	foreach my $part (@subdirs)
	{
		my $file = summaryFile($dir, $part);
		open(my $in, '<', $file) or (warn("** can't read $file: $!\n"), $problems++, next);
		binmode($in);
		my %sums;
		while (my $line = <$in>)
		{
			$line =~ s/\s+$//;		# either line ending
			$sums{$line} = 1 if $line ne '';
		}
		close($in);
		$parts{$part} = \%sums;
	}
	return \%parts;
}

# the games the database records for this directory, against every game in it:
# zip archives, other subdirectories and loose files
sub checkDatabase
{
	my ($dir, $parts) = @_;
	my $n = $Origin{$dir} ? $Origin{$dir}[0] : directoryNumber($dir);
	if (!defined($n))
	{
		print "** $dir: no game directory number in the variation table has this path\n";
		$problems++;
		return;
	}
	my $recorded = databaseGames($n);
	my %where;		# game name => [parts]
	foreach my $part (keys %$parts)
	{
		foreach my $line (keys %{$parts->{$part}})
		{
			my ($name) = $line =~ /^(.*) [0-9a-f]{8}$/ or next;
			push(@{$where{$name}}, $part eq '' ? 'loose' : $part);
		}
	}
	# each game once, however many copies of it are on disk.  A recorded game
	# anywhere in the directory is on disk; but only the saved games (loose files,
	# zip archives and games-* directories, named like name-yyyy-mm-dd-hhmm.sgf)
	# are expected to be recorded, not collections such as scored/ or test/
	my @missing = grep { !$where{$_} } sort keys %$recorded;
	my @saved = grep { /-\d{4}-\d\d-\d\d-\d{4}\.sgf$/i && grep { savedPlace($_) } @{$where{$_}} }
		sort keys %where;
	# games with a guest player, and asynchronous games (A!), are normally not recorded
	my @guests = grep { !$recorded->{$_} && hasGuest($_) } @saved;
	my @async = grep { !$recorded->{$_} && !hasGuest($_) && isAsync($_) } @saved;
	my @unrecorded = $missingOnly ? () : grep { !$recorded->{$_} && !hasGuest($_) && !isAsync($_) } @saved;
	# the summary line, always; "all ok" when there are no discrepancies
	{
		my $how = $Origin{$dir} ? $Origin{$dir}[1] : '';
		my $which = $how eq 'number' ? "directory $n, $dir (path looked up from the number)"
			: $how ne '' ? "$how: directory $n, $dir (number and path looked up from the game)"
			: "$dir, directory $n (number looked up from the path)";
		print((@missing || @unrecorded) ? '** ' : 'all ok: ', "$which: ",
			countOf(scalar(keys %$recorded), 'game'), " in the database, ",
			($missingOnly
				? scalar(@missing) . " of them missing from disk\n"
				: countOf(scalar(@saved), 'saved game') . " on disk, " . scalar(@guests) . " unrecorded with guests, "
					. scalar(@async) . " unrecorded asynchronous\n"));
	}
	if (@missing)
	{
		print "   ", scalar(@missing), " in the database but not on disk", examplesNote(scalar(@missing)), ":\n";
		print "- $_ ($recorded->{$_})\n" foreach examples(@missing);
	}
	if (@unrecorded)
	{
		print "   ", scalar(@unrecorded), " on disk with no database record", examplesNote(scalar(@unrecorded)), ":\n";
		print "+ $_ (in ", join(',', sort @{$where{$_}}), ")\n" foreach examples(@unrecorded);
	}
	$differences++ if @missing || @unrecorded;
}

# true for the places saved games are kept: loose, archive-yyyy, and
# directory archives named like games-Dec-12-2026
sub savedPlace
{
	my ($part) = @_;
	return $part eq 'loose' || $part =~ /^archive-\d{4}$/
		|| $part =~ /^games-(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)-\d+[a-z]?-\d{4}$/;
}

# true if a game name has a player named guest:
# [flags!]CODE-player-player...-yyyy-mm-dd-hhmm.sgf
sub hasGuest
{
	my ($name) = @_;
	$name =~ s/\.sgf$//i;
	$name =~ s/-\d{4}-\d\d-\d\d-\d{4}$//;
	$name =~ s/^.*!//;
	my (undef, @players) = split(/-/, $name);
	return scalar(grep { lc($_) eq 'guest' } @players);
}

# true if a game name is flagged asynchronous: A! among the flags before the
# game code, as in A!HV-... or U!A!Z24-...
sub isAsync
{
	my ($name) = @_;
	my ($flags) = $name =~ /^((?:[^-!]*!)*)/;
	return scalar(grep { $_ eq 'A' } split(/!/, $flags));
}

# the first --show (default 5) of a list, or all of it with --verbose
sub examples
{
	my @list = @_;
	return ($verbose || @list <= $show) ? @list : @list[0 .. $show - 1];
}

sub examplesNote
{
	my ($n) = @_;
	return ($verbose || $n <= $show) ? '' : ($show == 0 ? ', not listed' : ", the first $show");
}

# the zip universe is the archive-* subdirectories, the directory universe the others
sub inUniverse
{
	my ($universe, $part) = @_;
	return ($part =~ /^archive-/) == ($universe eq 'zip');
}

# compare saved and current "name crc" lines; returns (missing, changed, new)
# where changed are the current lines for names that also have a missing line
sub differences
{
	my ($was, $is) = @_;
	my @missing = grep { !$is->{$_} } sort keys %$was;
	my @new = grep { !$was->{$_} } sort keys %$is;
	my %missingName = map { (split(' ', $_))[0] => 1 } @missing;
	my @changed = grep { $missingName{(split(' ', $_))[0]} } @new;
	my %isChanged = map { $_ => 1 } @changed;
	return (\@missing, \@changed, [grep { !$isChanged{$_} } @new]);
}

# "1 game", "3 games"
sub countOf
{
	my ($n, $what) = @_;
	return "$n $what" . ($n == 1 ? '' : 's');
}

sub newNote
{
	my ($n) = @_;
	return $n ? ", $n new " . ($n == 1 ? 'game' : 'games') : '';
}

# each subdirectory against its own saved summary
sub verifySubdirectories
{
	my ($dir, $now) = @_;
	my $saved = loadSummaries($dir);
	if (!%$saved)
	{
		print "** $dir: no saved summaries\n";
		$problems++;
		return;
	}
	my ($good, $added) = (0, 0);
	foreach my $part (sort keys %$saved)
	{
		my ($missing, $changed, $new) = differences($saved->{$part}, $now->{$part} || {});
		$added += scalar(@$new);
		if (@$missing)
		{
			print "** $dir/$part: ", scalar(@$missing), " of the ", scalar(keys %{$saved->{$part}}),
				" games in its summary are missing or changed\n";
			print "- $_\n" foreach @$missing;
			print "+ $_\n" foreach @$changed;
			$differences++;
		}
		else
		{
			$good++;
		}
		if ($verbose)
		{
			print "  new in $part: $_\n" foreach @$new;
		}
	}
	# without --verbose, only the discrepancies above are listed
	if ($verbose)
	{
		my @unsummarized = grep { !$saved->{$_} } sort keys %$now;
		print "$dir: $good of ", scalar(keys %$saved), " subdirectories match their summaries", newNote($added),
			(@unsummarized ? "; no summary yet: " . join(', ', @unsummarized) : ''), "\n";
	}
}

# the zip universe and the directory universe as wholes, after a repair
sub verifySummaries
{
	my ($dir, $now) = @_;
	my $saved = loadSummaries($dir);
	if (!%$saved)
	{
		print "** $dir: no saved summaries\n";
		$problems++;
		return;
	}
	foreach my $universe ('zip', 'directory')
	{
		# { "name crc" => [parts] } for each side
		my (%was, %is);
		foreach my $part (grep { inUniverse($universe, $_) } keys %$saved)
		{
			push(@{$was{$_}}, $part) foreach keys %{$saved->{$part}};
		}
		foreach my $part (grep { inUniverse($universe, $_) } keys %$now)
		{
			push(@{$is{$_}}, $part) foreach keys %{$now->{$part}};
		}
		my @missing = grep { !$is{$_} } sort keys %was;
		my @new = grep { !$was{$_} } sort keys %is;
		# a new line for a game that also has a missing line is a changed game
		my %missingName = map { (split(' ', $_))[0] => 1 } @missing;
		my @changed = grep { $missingName{(split(' ', $_))[0]} } @new;
		my $added = scalar(@new) - scalar(@changed);
		my $note = $added ? ", $added new " . ($added == 1 ? 'game' : 'games') : '';
		if (@missing)
		{
			print "** $dir: $universe archives differ from the saved summaries$note\n";
			print "- $_ (was in ", join(',', sort @{$was{$_}}), ")\n" foreach @missing;
			print "+ $_ (now in ", join(',', sort @{$is{$_}}), ")\n" foreach @changed;
			$differences++;
		}
		else
		{
			print "$dir: $universe archives match the saved summaries$note\n";
		}
		if ($verbose)
		{
			my %isChanged = map { $_ => 1 } @changed;
			print "  new: $_ (in ", join(',', sort @{$is{$_}}), ")\n" foreach grep { !$isChanged{$_} } @new;
		}
	}
}
