#!/usr/bin/perl
#
# store_listing.pl -- generate app store listing text from the variation table.
#
#   cd cgi-bin/util
#   perl store_listing.pl > store_listing.html      (open it in a browser)
#   also writes play_short.txt, play_full.txt and apple_keywords.txt
#
# Uses the included games (variation.included=1), grouped by familyname, with
#   metadata: display_name, blurb, aliases, game_type, bgg.users_rated
#   play counts for the last 12 months from the gamerecord tables
# and produces, each with a character count:
#   Google Play: short description (80), full description (4000)
#   Apple: keyword field (100), subtitle suggestions (30),
#          the top games for custom product pages with their keywords
#   a table of every game's score, so you can see why it ranked where it did
#
use strict;
use warnings;
use FindBin;
use JSON::PP;
use Unicode::Normalize qw(NFD);

my $CGIBIN;
BEGIN
{
    ($CGIBIN) = grep { -e "$_/include.pl" } ($FindBin::Bin, "$FindBin::Bin/..");
    $CGIBIN = $FindBin::Bin unless defined $CGIBIN;
    unshift @INC, $CGIBIN;
}

# ---------------------------------------------------------------- settings

my $APP_TITLE    = 'Boardspace.net';     # current store title
my $APP_SUBTITLE = '';                   # current Apple subtitle
my $CPP_COUNT    = 70;                   # Apple custom product page limit
my $PLAY_DAYS    = 365;

my $INTRO = "Boardspace.net is a free online community for abstract strategy and board games. "
          . "Play live against other people, by turn-based correspondence, in pass-and-play mode, "
          . "or against built-in robots. No ads and no in-app purchases: just the games. "
          . "The same account works on Android, iOS, Mac and PC, so you can play anyone, anywhere.";

# section headings for game_type, in no particular order (sections are
# ordered by the combined score of their games)
my %TYPE_HEADING =
(
    'connection'         => 'Connection games',
    'territory'          => 'Territory and area control',
    'capture'            => 'Capture games',
    'stacking'           => 'Stacking games',
    'race'               => 'Race games',
    'n-in-a-row'         => 'N-in-a-row games',
    'pattern'            => 'Pattern games',
    'tile'               => 'Tile and placement games',
    'pushing'            => 'Pushing games',
    'chess-variant'      => 'Chess and chess variants',
    'checkers-variant'   => 'Checkers and draughts',
    'hidden-information' => 'Hidden information and deduction',
    'word'               => 'Word games',
    'euro'               => 'Euro-style strategy games',
    'auction'            => 'Auction and bidding games',
    'card'               => 'Card games',
    'party'              => 'Party games',
    'sowing'             => 'Sowing games',
);

# words that never earn a place in the Apple keyword field
my %STOP = map { $_ => 1 } qw(the of and a an in on at to game games board play online standard
                              variant variants with by for x);

# ---------------------------------------------------------------- main

my $json = JSON::PP->new->utf8->relaxed;
binmode STDOUT, ':encoding(UTF-8)';
main();
exit 0;

sub main
{
    require "$CGIBIN/include.pl";
    require "$CGIBIN/tlib/gs_db.pl";
    my $dbh = &connect('store_listing.pl') or die "can't connect to the database\n";
    $dbh->{RaiseError} = 1;
    $dbh->{PrintError} = 0;

    my $rows = $dbh->selectall_arrayref(
        'SELECT code, name, familyname, max_players, description, metadata FROM variation WHERE included = 1',
        { Slice => {} });
    my %plays = play_counts($dbh);
    &disconnect($dbh);

    my @warnings;
    my $games = group_families($rows, \%plays, \@warnings);
    my @ranked = sort { $b->{score} <=> $a->{score} || $a->{display} cmp $b->{display} } values %$games;

    my %out;
    $out{short}    = play_short(\@ranked);
    $out{full}     = play_full(\@ranked, \@warnings);
    $out{keywords} = apple_keywords(\@ranked);
    $out{subtitles} = [ subtitles(\@ranked) ];
    print report(\@ranked, \%out, \@warnings);
    # the same text as plain files, to copy without going through a web page
    write_text('play_short.txt', $out{short});
    write_text('play_full.txt', $out{full});
    write_text('apple_keywords.txt', $out{keywords});
}

# games played in the last $PLAY_DAYS days, by variation name
# UTF-8 text file in the current directory, CRLF line ends on Windows
sub write_text
{
    my ($file, $text) = @_;
    my $layer = $^O eq 'MSWin32' ? ':raw:encoding(UTF-8):crlf' : ':raw:encoding(UTF-8)';
    open(my $fh, ">$layer", $file) or die "can't write $file: $!\n";
    print $fh $text;
    print $fh "\n" unless $text =~ /\n\z/;
    close $fh;
    print STDERR "wrote $file\n";
}

sub play_counts
{
    my ($dbh) = @_;
    my %n;
    for my $t (qw(zertz_gamerecord mp_gamerecord sp_gamerecord))
    {
        my $r = eval
        {
            $dbh->selectall_arrayref("SELECT variation, COUNT(*) FROM `$t`"
                . " WHERE gmtdate > DATE_SUB(NOW(), INTERVAL $PLAY_DAYS DAY) GROUP BY variation");
        };
        next unless $r;
        $n{ $_->[0] } += $_->[1] for grep { defined $_->[0] } @$r;
    }
    return %n;
}

sub metadata_of
{
    my ($r) = @_;
    my $md = eval { $json->decode($r->{metadata} // '') };
    return ref $md eq 'HASH' ? $md : {};
}

# one entry per familyname: representative row's metadata, summed plays
sub group_families
{
    my ($rows, $plays, $warnings) = @_;
    my %fam;
    for my $r (@$rows)
    {
        push @{ $fam{ $r->{familyname} } }, $r;
    }
    my %games;
    for my $f (sort keys %fam)
    {
        my @members = sort { $a->{name} cmp $b->{name} } @{ $fam{$f} };
        my ($rep) = grep { $_->{name} eq $f } @members;
        $rep ||= $members[0];
        my $md = metadata_of($rep);
        my $display = $md->{display_name};
        if (!defined $display || $display eq '')
        {
            $display = clean_description($rep->{description}) || $rep->{name};
            push @$warnings, "$f: no display_name; using '$display'";
        }
        my $p = 0;
        $p += $plays->{ $_->{name} } // 0 for @members;
        my $rated = 0;
        for my $m (@members)
        {
            my $b = metadata_of($m)->{bgg};
            $rated = $b->{users_rated} if ref $b eq 'HASH' && ($b->{users_rated} // 0) > $rated;
        }
        my %alias;
        for my $m (@members)
        {
            my $a = metadata_of($m)->{aliases};
            $alias{$_} = 1 for grep { defined && $_ ne $display } (ref $a eq 'ARRAY' ? @$a : ());
        }
        push @$warnings, "$f: no blurb" unless defined $md->{blurb} && $md->{blurb} ne '';
        $games{$f} =
        {
            family   => $f,
            code     => $rep->{code},
            name     => $rep->{name},
            display  => $display,
            blurb    => $md->{blurb} // '',
            type     => $md->{game_type} // 'other',
            aliases  => [ sort keys %alias ],
            plays    => $p,
            rated    => $rated,
            variants => scalar(@members),
            # demand from BGG plus Boardspace's own activity; log scale so
            # neither one swamps the other
            score    => log10(1 + $rated) + log10(1 + $p),
        };
    }
    return \%games;
}

sub log10 { return log($_[0]) / log(10); }

sub clean_description
{
    my ($d) = @_;
    $d = '' unless defined $d;
    $d =~ s/^Standard\s+//i;
    $d =~ s/,.*$//;
    $d =~ s/\s+\d+x\d+.*$//;
    $d =~ s/\s+$//;
    return $d;
}

# ---------------------------------------------------------------- Google Play

sub play_short
{
    my ($ranked) = @_;
    my $total = scalar @$ranked;
    for (my $k = 6; $k >= 1; $k--)
    {
        my @names = map { $_->{display} } @$ranked[0 .. $k - 1];
        my $more = $total - $k;
        my $s = 'Play ' . join(', ', @names) . " & $more more strategy games online. No ads.";
        return $s if length($s) <= 80;
        $s = 'Play ' . join(', ', @names) . " & $more more games. No ads.";
        return $s if length($s) <= 80;
    }
    return 'Play over 100 strategy board games online. No ads.';
}

sub play_full
{
    my ($ranked, $warnings) = @_;
    my (%sect, %sect_score);
    for my $g (@$ranked)
    {
        my $h = $TYPE_HEADING{ $g->{type} } // 'Other games';
        push @{ $sect{$h} }, $g;
        $sect_score{$h} += $g->{score};
    }
    my @order = sort { $sect_score{$b} <=> $sect_score{$a} } keys %sect;
    my %drop;       # games whose blurb is dropped to fit, lowest score first
    my @by_low = reverse @$ranked;
    while (1)
    {
        # plain text: Play shows HTML tags literally; one game per line,
        # a blank line between sections
        my $text = $INTRO . "\n";
        for my $h (@order)
        {
            $text .= "\n" . uc($h) . "\n";
            for my $g (@{ $sect{$h} })
            {
                $text .= "\x{2022} $g->{display}"
                       . ($g->{blurb} ne '' && !$drop{ $g->{family} } ? " \x{2013} $g->{blurb}" : '') . "\n";
            }
        }
        return $text if length($text) <= 4000;
        my $g = shift @by_low;
        if (!$g)
        {
            push @$warnings, 'full description is over 4000 characters even without blurbs';
            return $text;
        }
        $drop{ $g->{family} } = 1 if $g->{blurb} ne '';
    }
}

# ---------------------------------------------------------------- Apple

sub words_of
{
    my ($s) = @_;
    $s = lc($s // '');
    $s =~ s/[\x{2019}']//g;
    return grep { length($_) >= 2 && !$STOP{$_} } split /[^\p{L}\p{N}+]+/, $s;
}

# a whole game name as a keyword entry: lower case, accents removed (Apple's
# search matches zertz and zèrtz alike), punctuation reduced to spaces
sub keyword_of
{
    my ($s) = @_;
    $s = NFD(lc($s // ''));
    $s =~ s/\p{Mn}//g;
    $s =~ s/[\x{2019}'.]//g;
    $s =~ s/[^\p{L}\p{N}+]+/ /g;
    $s =~ s/^\s+|\s+$//g;
    return $s;
}

# greedy fill of 100 characters with whole names (and aliases), by score per
# character.  Splitting names into words would spend the space on fragments
# like "away" or "row"; names already covered by the title or subtitle are free
# in Apple's index and are left out.
sub apple_keywords
{
    my ($ranked) = @_;
    my %have = map { $_ => 1 } words_of("$APP_TITLE $APP_SUBTITLE");
    my %value;
    for my $g (@$ranked)
    {
        for my $k (map { keyword_of($_) } $g->{display}, @{ $g->{aliases} })
        {
            next if $k eq '' || $STOP{$k};
            my @w = grep { length($_) >= 2 && !$STOP{$_} } split / /, $k;
            next if !@w || !grep { !$have{$_} } @w;
            $value{$k} = $g->{score} if !defined $value{$k} || $g->{score} > $value{$k};
        }
    }
    my @cand = sort { $value{$b} / (length($b) + 1) <=> $value{$a} / (length($a) + 1) || $a cmp $b }
               grep { $value{$_} > 0 } keys %value;
    my (@picked, $len);
    $len = 0;
    for my $k (@cand)
    {
        my $add = length($k) + (@picked ? 1 : 0);
        next if $len + $add > 100;
        push @picked, $k;
        $len += $add;
    }
    return join(',', @picked);
}

sub subtitles
{
    my ($ranked) = @_;
    my $total = scalar @$ranked;
    my @s;
    for my $k (1 .. 3)
    {
        my @names = map { $_->{display} } @$ranked[0 .. $k - 1];
        for my $tail ("& $total+ more", '& more')
        {
            my $s = join(', ', @names) . " $tail";
            push @s, $s if length($s) <= 30;
        }
    }
    my %seen;
    return grep { !$seen{$_}++ } @s;
}

# ---------------------------------------------------------------- report

sub h
{
    my ($s) = @_;
    $s = '' unless defined $s;
    $s =~ s/&/&amp;/g;
    $s =~ s/</&lt;/g;
    $s =~ s/>/&gt;/g;
    $s =~ s/"/&quot;/g;
    return $s;
}

sub block
{
    my ($title, $text, $limit, $rows) = @_;
    my $n = length $text;
    my $cls = $n > $limit ? 'over' : 'ok';
    return "<h2>" . h($title) . "</h2><p class='$cls'>$n / $limit characters</p>"
         . "<textarea readonly rows='" . ($rows || 3) . "' cols='110' onclick='this.select()'>"
         . h($text) . "</textarea>\n";
}

sub report
{
    my ($ranked, $out, $warnings) = @_;
    my @t = localtime;
    my $when = sprintf('%04d-%02d-%02d %02d:%02d', $t[5] + 1900, $t[4] + 1, @t[3, 2, 1]);
    my $html = <<"HEAD";
<!DOCTYPE html>
<html><head><meta charset="utf-8"><title>Boardspace store listing</title>
<style>
body { font-family: sans-serif; margin: 1em 2em; max-width: 1100px; }
textarea { font-family: inherit; font-size: 14px; width: 100%; }
table { border-collapse: collapse; }
td, th { border: 1px solid #ccc; padding: 2px 6px; text-align: left; vertical-align: top; }
td.n { text-align: right; }
.ok { color: #060; } .over { color: #c00; font-weight: bold; }
.warn { color: #b60; }
</style></head><body>
<h1>Boardspace store listing</h1>
<p>Generated $when from @{[ scalar @$ranked ]} included games (grouped by familyname).
Score = log10(1 + BGG ratings) + log10(1 + Boardspace games in the last $PLAY_DAYS days).
Click a box to select its text.</p>
HEAD
    $html .= block('Google Play: short description', $out->{short}, 80, 2);
    $html .= block('Google Play: full description', $out->{full}, 4000, 30);
    $html .= block('Apple: keyword field', $out->{keywords}, 100, 2);
    $html .= "<p>Leaves out words already in the title ('" . h($APP_TITLE) . "')"
           . ($APP_SUBTITLE ne '' ? " and subtitle ('" . h($APP_SUBTITLE) . "')" : '')
           . "; set \$APP_SUBTITLE at the top of the script once you choose one.</p>";
    $html .= "<h2>Apple: subtitle suggestions (30 max)</h2><ul>"
           . join('', map { '<li>' . h($_) . ' <span class="ok">(' . length($_) . ')</span></li>' } @{ $out->{subtitles} })
           . "</ul>";

    my $n = @$ranked < $CPP_COUNT ? scalar @$ranked : $CPP_COUNT;
    $html .= "<h2>Apple: custom product pages (top $n)</h2>"
           . "<p>Each page gets the game's own screenshots and is shown for its keywords. "
           . "Keywords: the game name and its aliases.</p><table><tr><th>#</th><th>game</th>"
           . "<th>keywords</th><th>caption</th><th>code / name</th></tr>";
    for my $i (0 .. $n - 1)
    {
        my $g = $ranked->[$i];
        my %kw;
        my @kw = grep { !$kw{$_}++ } map { lc } $g->{display}, @{ $g->{aliases} };
        $html .= '<tr><td class="n">' . ($i + 1) . '</td><td>' . h($g->{display}) . '</td><td>'
               . h(join(', ', @kw)) . '</td><td>' . h("Play $g->{display} online") . '</td><td>'
               . h("$g->{code} / $g->{name}") . '</td></tr>';
    }
    $html .= '</table>';

    $html .= "<h2>All games by score</h2><table><tr><th>#</th><th>game</th><th>type</th>"
           . "<th>BGG ratings</th><th>plays</th><th>variants</th><th>score</th></tr>";
    my $i = 0;
    for my $g (@$ranked)
    {
        $html .= '<tr><td class="n">' . ++$i . '</td><td>' . h($g->{display}) . '</td><td>' . h($g->{type})
               . '</td><td class="n">' . $g->{rated} . '</td><td class="n">' . $g->{plays}
               . '</td><td class="n">' . $g->{variants} . '</td><td class="n">'
               . sprintf('%.2f', $g->{score}) . '</td></tr>';
    }
    $html .= '</table>';
    if (@$warnings)
    {
        $html .= '<h2>Warnings</h2><ul class="warn">' . join('', map { '<li>' . h($_) . '</li>' } @$warnings) . '</ul>';
    }
    $html .= "</body></html>\n";
    return $html;
}
