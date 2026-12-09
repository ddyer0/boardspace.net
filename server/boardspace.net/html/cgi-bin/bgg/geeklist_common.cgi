#!/usr/bin/perl
#
# geeklist_common.cgi -- "which geeklists contain both game X and game Y?"
#
# Two steps:
#   x, y        game names, BGG ids or boardgamegeek.com/boardgame/... URLs.
#               Shows BGG's matches for each, with icons, links and checkboxes.
#   gx, gy      (repeatable) the ticked game ids; with these, also finds the
#               geeklists containing any gx game and any gy game.
#   alltypes    1 = include flea-market / trade / auction lists (hidden by default)
#   icon=N      redirect to BGG's 75x75 image N (used for the candidate icons)
#   gicon=N     the same for game N's main image
#
# Uses BGG's undocumented web API (the calls BGG's own pages make, no login needed):
#   GET https://boardgamegeek.com/search/boardgame?nosession=1&q=NAME&showcount=N
#       (with Accept: application/json)  -> {"items":[{objectid,name,yearpublished,...}]}
#       BGG may refuse this from a server; then the official XML API is used instead:
#   GET https://boardgamegeek.com/xmlapi2/search?query=NAME&type=boardgame
#       Authorization: Bearer <application token>, from BGG_TOKEN in the environment
#       or $::bgg_token in cgi-bin/include.pl (the same token geeklist_check.cgi uses)
#   GET https://boardgamegeek.com/xmlapi2/thing?stats=1&id=A,B,...  (same token; up to 20 ids)
#       -> ratings counts and thumbnails, to rank and illustrate the XML search results
#   GET https://api.geekdo.com/api/geekitems?objectid=ID&objecttype=thing&nosession=1
#       -> {"item":{name,yearpublished,href,...}}
#   GET https://api.geekdo.com/api/images/N -> {"images":{"square":{"url":...},...}}
#   GET https://api.geekdo.com/api/geeklist?objectid=ID&objecttype=thing&nosession=1&showcount=50&pageid=P
#       (was /api/geeklists until BGG renamed it, Dec 2026)
#       -> {"lists":[{href,title,username,numitems,numrecommend,postdate,lastreplydate}],
#           "config":{"numitems":N,"endpage":P}}
#       50 lists per page, most-thumbed lists first.
#
# Each game's geeklists are cached in the temp directory for $CACHE_SECONDS.
# A game on more than $MAX_PAGES pages of lists (e.g. Catan, ~11000 lists) is
# read only that far -- its most-thumbed lists -- and the page says so.
#
# Needs only core Perl modules plus IO::Socket::SSL and Net::SSLeay for https
# (Debian: libio-socket-ssl-perl libnet-ssleay-perl).

use strict;
use warnings;
use HTTP::Tiny;
use JSON::PP;
use File::Spec;
use Time::HiRes qw(sleep);

my $BGG           = 'https://boardgamegeek.com';
my $API           = 'https://api.geekdo.com/api';
my $MAX_PAGES     = 120;          # 6000 lists per game
my $CACHE_SECONDS = 6 * 3600;
my $DELAY         = 0.25;         # seconds between BGG requests
my $CACHE_DIR     = $ENV{GEEKLIST_CACHE_DIR} || File::Spec->tmpdir();

# lists that are really sale/trade listings, matched on the title
my $TRADE_RE = qr/\b(flea|market(?:place)?|math\s*trade|trades?|trading|auctions?|for\s+sale|sales?|selling|swap|bazaar|garage|thrift|no\s*ship|virtual\s+flea|vfm|marketplace)\b/i;

$| = 1;
binmode STDOUT, ':encoding(UTF-8)';
my $json = JSON::PP->new->utf8->canonical;
my $http = HTTP::Tiny->new(agent => 'boardspace-geeklist-common', timeout => 30,
                           default_headers => { 'Accept' => 'application/json' });

my $bgg_failed = 0;              # set when a BGG request fails or returns non-JSON
my $bgg_error  = '';             # what went wrong, for the error message
my %q = read_params();
my $xs = trim($q{x}[0]);
my $ys = trim($q{y}[0]);
my $alltypes = ($q{alltypes}[0] // '') eq '1';
my @gx = ids($q{gx});
my @gy = ids($q{gy});
my $refresh = ($q{refresh}[0] // '') eq '1';     # ignore cached geeklist data

if (defined $q{icon} || defined $q{gicon})
{
    serve_icon($q{icon} ? $q{icon}[0] : undef, $q{gicon} ? $q{gicon}[0] : undef);
    exit;
}

print "Content-Type: text/html; charset=utf-8\n\n";
page_top();
show_search_form();

if (length $xs && length $ys)
{
    my $picked = ($q{step}[0] // '') eq '2';     # the candidate form was submitted
    my $cx = candidates($xs, \@gx, $picked);
    my $cy = candidates($ys, \@gy, $picked);
    if ($cx && $cy)
    {
        if ($picked)
        {
            # results first, so the page visibly changes; the selection follows for another try
            run_query([ grep { $_->{checked} } @$cx ], [ grep { $_->{checked} } @$cy ]);
            print "<h2 class=again>Change the selection</h2>\n";
        }
        show_candidates($cx, $cy, $picked);
    }
}
elsif (length $xs || length $ys)
{
    print "<p class=err>Enter two games.</p>\n";
}
page_bottom();
exit;

# ---------------------------------------------------------------------------

sub ids
{
    my ($v) = @_;
    my %seen;
    my @ids = grep { /^\d{1,9}$/ && !$seen{$_}++ } @{ $v || [] };
    splice(@ids, 10) if @ids > 10;
    return @ids;
}

# candidate games for one input: [ {id,name,year,imageid,checked}, ... ] or undef after an error
sub candidates
{
    my ($input, $selected, $submitted) = @_;
    my %sel = map { $_ => 1 } @$selected;
    my @c;
    my $id;
    if ($input =~ /^\s*(\d+)\s*$/)                       { $id = $1; }
    elsif ($input =~ m{boardgamegeek\.com/\w+/(\d+)}i)   { $id = $1; }
    if (defined $id)
    {
        my $g = game_by_id($id);
        push @c, $g if $g;
    }
    else
    {
        push @c, search_games($input);
    }
    # keep earlier choices that aren't among this search's matches
    my %have = map { $_->{id} => 1 } @c;
    for my $sid (@$selected)
    {
        next if $have{$sid};
        my $g = game_by_id($sid);
        push @c, $g if $g;
    }
    if (!@c)
    {
        print "<p class=err>", ($bgg_failed ? "BGG didn't answer the search for" : "Couldn't find a game matching"),
            " <b>", h($input), "</b>", ($bgg_failed ? "; try again in a minute." : " on BGG."), "</p>\n";
        print "<p class=note>BGG said: ", h($bgg_error), "</p>\n" if $bgg_failed && length $bgg_error;
        return;
    }
    if (%sel || $submitted)
    {
        $_->{checked} = $sel{ $_->{id} } ? 1 : 0 for @c;
    }
    else
    {
        # default: an exact name match, else BGG's best match
        my ($pick) = grep { lc $_->{name} eq lc $input } @c;
        $pick //= $c[0];
        $pick->{checked} = 1;
    }
    return \@c;
}

# BGG's own site search (ranked, has image ids); if BGG refuses it, the XML API search
sub search_games
{
    my ($input) = @_;
    my @c;
    my $j = get_json("$BGG/search/boardgame?nosession=1&q=" . u($input) . "&showcount=10");
    for my $i (@{ ($j && $j->{items}) || [] })
    {
        next unless defined $i->{objectid} && $i->{objectid} =~ /^\d+$/;
        push @c, { id => $i->{objectid}, name => $i->{name} // "game $i->{objectid}",
                   year => $i->{yearpublished}, imageid => $i->{rep_imageid} };
    }
    return @c if $j;

    my $site_error = $bgg_error;
    my $token = bgg_token();
    if (!$token)
    {
        $bgg_error = "site search: $site_error; no XML API token configured for the fallback";
        return;
    }
    my $r = $http->get("$BGG/xmlapi2/search?query=" . u($input) . "&type=boardgame",
        { headers => { 'Authorization' => "Bearer $token", 'Accept' => 'application/xml' } });
    if (!$r->{success} || $r->{content} !~ /<items\b/)
    {
        $bgg_error = "site search: $site_error; XML API search: " . describe($r);
        return;
    }
    $bgg_failed = 0;
    $bgg_error = '';
    my $xml = $r->{content};
    utf8::decode($xml);
    my %seen;
    while ($xml =~ m{<item\b[^>]*\bid="(\d+)"[^>]*>(.*?)</item>}gs)
    {
        my ($id, $body) = ($1, $2);
        next if $seen{$id}++;
        my ($name) = $body =~ m{<name\b[^>]*\bvalue="([^"]*)"};
        my ($year) = $body =~ m{<yearpublished\b[^>]*\bvalue="(\d+)"};
        push @c, { id => $id, name => unxml($name // "game $id"), year => $year };
    }
    # the XML API search doesn't rank: group by how well the name matches,
    # then by popularity (number of ratings), looked up for the best 20
    my $lq = lc $input;
    my $rank = sub
    {
        my $n = lc $_[0]{name};
        return $n eq $lq ? 0 : index($n, $lq) == 0 ? 1 : $n =~ /\b\Q$lq\E\b/ ? 2 : 3;
    };
    @c = sort { $rank->($a) <=> $rank->($b) || length($a->{name}) <=> length($b->{name}) || $a->{id} <=> $b->{id} } @c;
    splice(@c, 20) if @c > 20;
    add_stats($token, \@c);
    @c = sort
    {
        $rank->($a) <=> $rank->($b)
            || ($b->{ratings} // -1) <=> ($a->{ratings} // -1)
            || length($a->{name}) <=> length($b->{name})
    } @c;
    splice(@c, 10) if @c > 10;
    return @c;
}

# ratings count and thumbnail for up to 20 games, from the XML API (one request)
sub add_stats
{
    my ($token, $games) = @_;
    return unless @$games;
    my $r = $http->get("$BGG/xmlapi2/thing?stats=1&id=" . join(',', map { $_->{id} } @$games),
        { headers => { 'Authorization' => "Bearer $token", 'Accept' => 'application/xml' } });
    return unless $r->{success};
    my %by = map { $_->{id} => $_ } @$games;
    while ($r->{content} =~ m{<item\b[^>]*\bid="(\d+)"[^>]*>(.*?)</item>}gs)
    {
        my ($id, $body) = ($1, $2);
        my $g = $by{$id} or next;
        $g->{ratings} = $1 if $body =~ m{<usersrated\b[^>]*\bvalue="(\d+)"};
        if ($body =~ m{<thumbnail>\s*(https://cf\.geekdo-images\.com/[^<\s"]+)\s*</thumbnail>})
        {
            $g->{thumb} = $1;
        }
    }
}

sub bgg_token
{
    return $ENV{BGG_TOKEN} if $ENV{BGG_TOKEN};
    no warnings 'once';
    if (!defined $::bgg_token)
    {
        require FindBin;
        eval { require "$FindBin::Bin/../include.pl"; };
    }
    return $::bgg_token;
}

sub unxml
{
    my ($s) = @_;
    $s =~ s/&#(\d+);/chr($1)/ge;
    $s =~ s/&#x([0-9a-fA-F]+);/chr(hex($1))/ge;
    $s =~ s/&quot;/"/g; $s =~ s/&apos;/'/g; $s =~ s/&lt;/</g; $s =~ s/&gt;/>/g; $s =~ s/&amp;/&/g;
    return $s;
}

# a short description of a failed HTTP::Tiny response
sub describe
{
    my ($r) = @_;
    my $ct = $r->{headers}{'content-type'} // '';
    if ($r->{status} == 599)
    {
        my $m = $r->{content} // '';
        $m =~ s/\s+/ /g;
        return 'connection failed: ' . substr($m, 0, 150);
    }
    return "HTTP $r->{status} $r->{reason}" . ($ct ? " ($ct)" : '')
        . (($r->{content} // '') =~ /cloudflare|cf-chl|challenge/i ? ', a Cloudflare bot check' : '');
}

sub game_by_id
{
    my ($id) = @_;
    my $j = get_json("$API/geekitems?objectid=$id&objecttype=thing&nosession=1");
    return unless $j && $j->{item} && defined $j->{item}{name};
    return { id => $id, name => $j->{item}{name}, year => $j->{item}{yearpublished},
             imageid => $j->{item}{imageid} };
}

sub show_candidates
{
    my ($cx, $cy, $picked) = @_;
    my $checked = $alltypes ? ' checked' : '';
    print qq{<form method=get class=pick>\n<input type=hidden name=step value=2>\n<input type=hidden name=x value="}, h($xs),
        qq{">\n<input type=hidden name=y value="}, h($ys), qq{">\n<div class=cols>\n};
    for ([$xs, $cx, 'gx'], [$ys, $cy, 'gy'])
    {
        my ($input, $c, $name) = @$_;
        print "<fieldset><legend>", h($input), "</legend>\n";
        for my $g (@$c)
        {
            my $icon = $g->{thumb}
                ? sprintf(qq{<img src="%s" width=40 height=40 loading=lazy alt="">}, h($g->{thumb}))
                : ($g->{imageid} // '') =~ /^[1-9]\d*$/
                ? qq{<img src="?icon=$g->{imageid}" width=40 height=40 loading=lazy alt="">}
                : exists $g->{imageid}
                ? qq{<span class=noimg></span>}
                : qq{<img src="?gicon=$g->{id}" width=40 height=40 loading=lazy alt="">};
            printf qq{<label class=cand><input type=checkbox name=%s value=%d%s> %s }
                . qq{<a href="%s/boardgame/%d" target="_blank">%s</a>%s%s</label>\n},
                $name, $g->{id}, ($g->{checked} ? ' checked' : ''), $icon, $BGG, $g->{id}, h($g->{name}),
                ($g->{year} ? ' <span class=yr>(' . h($g->{year}) . ')</span>' : ''),
                (defined $g->{ratings} ? ' <span class=yr>&middot; ' . commas($g->{ratings}) . ' ratings</span>' : '');
        }
        print "</fieldset>\n";
    }
    print qq{</div>\n<label class=chk><input type=checkbox name=alltypes value=1$checked> include flea-market, trade and auction lists</label>\n},
        qq{<button>Find geeklists with both</button>\n</form>\n};
    print "<p class=note>Tick the games you mean, then search. Ticking more than one on a side finds lists with any of them.</p>\n"
        unless $picked;
}

sub run_query
{
    my ($xg, $yg) = @_;
    if (!@$xg || !@$yg)
    {
        print "<p class=err>Tick at least one game on each side.</p>\n";
        return;
    }
    my %xid = map { $_->{id} => 1 } @$xg;
    if (grep { $xid{ $_->{id} } } @$yg)
    {
        print "<p class=err>The same game is ticked on both sides.</p>\n";
        return;
    }

    # listid -> { info => {...}, x => [ [game, href], ... ], y => [ ... ] }
    my %lists;
    my @truncated;
    my @summary;
    for ([$xg, 'x'], [$yg, 'y'])
    {
        my ($games, $side) = @$_;
        for my $g (@$games)
        {
            my $s = game_lists($g) or return;
            push @truncated, $s if $s->{truncated};
            push @summary, sprintf '%s is on %d geeklist%s%s', game_link($g), $s->{total}, ($s->{total} == 1 ? '' : 's'),
                $s->{fetched} && time - $s->{fetched} > 60 ? ' (read from BGG ' . ago($s->{fetched}) . ')' : '';
            for my $id (keys %{ $s->{lists} })
            {
                $lists{$id}{info} //= $s->{lists}{$id};
                push @{ $lists{$id}{$side} }, [ $g, $s->{lists}{$id}{href} ];
            }
        }
    }

    my @both = grep { $lists{$_}{x} && $lists{$_}{y} } keys %lists;
    my @shown = $alltypes ? @both : grep { $lists{$_}{info}{title} !~ $TRADE_RE } @both;
    my $hidden = @both - @shown;
    @shown = sort
    {
        $lists{$b}{info}{numrecommend} <=> $lists{$a}{info}{numrecommend} || $a <=> $b
    } @shown;

    print "<h2>", scalar(@shown), " geeklist", (@shown == 1 ? '' : 's'), " with ",
        join(' or ', map { game_link($_) } @$xg), " and ", join(' or ', map { game_link($_) } @$yg), "</h2>\n";
    if ($hidden)
    {
        my $q = join('&amp;', 'step=2', 'x=' . u($xs), 'y=' . u($ys), (map { "gx=$_->{id}" } @$xg),
                     (map { "gy=$_->{id}" } @$yg), 'alltypes=1');
        print "<p class=note>$hidden flea-market / trade / auction list", ($hidden == 1 ? ' is' : 's are'),
            " hidden. <a href=\"?$q\">Show all</a></p>\n";
    }
    my $requery = join('&amp;', 'step=2', 'x=' . u($xs), 'y=' . u($ys), (map { "gx=$_->{id}" } @$xg),
                       (map { "gy=$_->{id}" } @$yg), ($alltypes ? 'alltypes=1' : ()), 'refresh=1');
    print "<p class=note>", join('; ', @summary), ". <a href=\"?$requery\">Re-read from BGG</a></p>\n";
    for my $s (@truncated)
    {
        printf "<p class=note>%s is on %d geeklists; only the %d most-thumbed were checked, so some lists may be missing.</p>\n",
            game_link($s->{game}), $s->{total}, scalar keys %{ $s->{lists} };
    }
    return unless @shown;

    print "<table><tr><th>Geeklist</th><th>By</th><th>Items</th><th>Thumbs</th><th>Updated</th><th>Entries</th></tr>\n";
    for my $id (@shown)
    {
        my $l = $lists{$id}{info};
        my $updated = substr($l->{lastreplydate} || $l->{postdate} || '', 0, 10);
        my $entries = join(' &middot; ', map { sprintf '<a href="%s%s">%s</a>', $BGG, h($_->[1]), h($_->[0]{name}) }
                                         @{ $lists{$id}{x} }, @{ $lists{$id}{y} });
        printf "<tr><td><a href=\"%s/geeklist/%d\">%s</a></td><td><a href=\"%s/user/%s\">%s</a></td>"
            . "<td class=n>%s</td><td class=n>%s</td><td>%s</td><td>%s</td></tr>\n",
            $BGG, $id, h($l->{title}), $BGG, u($l->{username}), h($l->{username}),
            h($l->{numitems}), h($l->{numrecommend}), h($updated), $entries;
    }
    print "</table>\n";
}

# ?icon=IMAGEID -> redirect to BGG's 75x75 image for it (URL cached a week)
sub serve_icon
{
    my ($imgid, $gameid) = @_;
    my $url;
    if (!defined $imgid && defined $gameid && $gameid =~ /^(\d{1,9})$/)
    {
        my $g = game_by_id($1);
        $imgid = $g->{imageid} if $g;
    }
    if (defined $imgid && $imgid =~ /^(\d{1,10})$/)
    {
        $imgid = $1;
        my $cache = File::Spec->catfile($CACHE_DIR, "bgg-icon-$imgid.txt");
        if (-f $cache && time - (stat $cache)[9] < 7 * 86400 && open(my $fh, '<', $cache))
        {
            $url = <$fh>;
            close $fh;
        }
        if (!defined $url || $url !~ m{^https://cf\.geekdo-images\.com/\S+$})
        {
            my $j = get_json("$API/images/$imgid");
            my $im = ($j && $j->{images}) || {};
            $url = ($im->{square} && $im->{square}{url}) || ($im->{micro} && $im->{micro}{url});
            if (defined $url && $url =~ m{^https://cf\.geekdo-images\.com/\S+$} && open(my $fh, '>', "$cache.$$"))
            {
                print $fh $url;
                close $fh;
                rename "$cache.$$", $cache;
            }
        }
    }
    if (defined $url && $url =~ m{^(https://cf\.geekdo-images\.com/\S+)$})
    {
        print "Status: 302 Found\nLocation: $1\nCache-Control: public, max-age=86400\n\n";
    }
    else
    {
        print "Status: 404 Not Found\nContent-Type: text/plain\n\nno image\n";
    }
}

# all geeklists containing a game: { game, total, truncated, lists => { listid => {...} } }
sub game_lists
{
    my ($g) = @_;
    my $cache = File::Spec->catfile($CACHE_DIR, "bgg-gamelists-$g->{id}.json");
    if (!$refresh && -f $cache && time - (stat $cache)[9] < $CACHE_SECONDS)
    {
        my $c = eval { open(my $fh, '<:raw', $cache) or die; local $/; $json->decode(<$fh>) };
        # ignore empty entries left by earlier versions, which cached throttled replies
        if ($c && ref $c->{lists} eq 'HASH' && keys %{ $c->{lists} })
        {
            $c->{fetched} //= (stat $cache)[9];
            $c->{game} = $g;
            return $c;
        }
    }

    my %lists;
    my ($total, $endpage);
    print "<p class=prog>Reading the geeklists that contain ", game_link($g), ": ";
    for (my $page = 1; ; $page++)
    {
        my $j = get_json("$API/geeklist?objectid=$g->{id}&objecttype=thing&nosession=1&showcount=50&pageid=$page");
        # a real page has a lists array and a config with the totals; anything else
        # (an error or throttling reply) must not be taken for "no geeklists"
        if ($j && (ref $j->{lists} ne 'ARRAY' || ref $j->{config} ne 'HASH' || !defined $j->{config}{numitems}))
        {
            $bgg_error = 'an unexpected reply: ' . substr($json->encode($j), 0, 200);
            undef $j;
        }
        elsif ($j && !@{ $j->{lists} } && $j->{config}{numitems} > ($page - 1) * 50)
        {
            $bgg_error = "page $page came back empty although BGG counts $j->{config}{numitems} lists"
                . " (BGG may be limiting requests)";
            undef $j;
        }
        if (!$j)
        {
            if ($bgg_error =~ /^HTTP 404/)
            {
                print "</p><p class=err>BGG no longer answers the request for the geeklists containing ", game_link($g),
                    " (HTTP 404). BGG has changed its site, and this tool needs updating to match.</p>\n";
                return;
            }
            print "</p><p class=err>BGG didn't answer while reading the geeklists for ", game_link($g),
                "; try again in a minute.</p>\n";
            print "<p class=note>BGG said: ", h($bgg_error), "</p>\n" if length $bgg_error;
            return;
        }
        $total   //= $j->{config}{numitems} // 0;
        $endpage //= $j->{config}{endpage} // 1;
        for my $l (@{ $j->{lists} || [] })
        {
            next unless ($l->{href} // '') =~ m{/geeklist/(\d+)};
            $lists{$1} //= {
                href         => $l->{href},
                title        => $l->{title} // "geeklist $1",
                username     => $l->{username} // '',
                numitems     => $l->{numitems} // 0,
                numrecommend => $l->{numrecommend} // 0,
                postdate     => $l->{postdate},
                lastreplydate=> $l->{lastreplydate},
            };
        }
        print "$page ";
        last if $page >= $endpage || !@{ $j->{lists} || [] } || $page >= $MAX_PAGES;
        sleep $DELAY;
    }
    print "done.</p>\n";

    my $s = { total => $total, truncated => ($endpage > $MAX_PAGES ? 1 : 0), lists => \%lists,
              fetched => time };
    if (%lists && open(my $fh, '>:raw', "$cache.$$"))
    {
        print $fh $json->encode($s);
        close $fh;
        rename "$cache.$$", $cache;
    }
    $s->{game} = $g;
    return $s;
}

sub get_json
{
    my ($url) = @_;
    for my $attempt (1 .. 3)
    {
        my $r = $http->get($url);
        if ($r->{success})
        {
            my $v = eval { $json->decode($r->{content}) };
            return $v if ref $v;
            $bgg_failed = 1;                         # not JSON (an HTML page)
            $bgg_error = 'a web page instead of data from ' . ($url =~ m{^(https://[^/?]+/[^?]*)} ? $1 : 'BGG')
                . ' (' . describe($r) . ')';
            return;
        }
        if ($r->{status} == 404)
        {
            $bgg_error = describe($r);               # no such game -- or a request BGG no longer supports
            return;
        }
        if ($r->{status} != 429 && $r->{status} < 500)
        {
            $bgg_failed = 1;
            $bgg_error = describe($r);
            return;
        }
        $bgg_error = describe($r);
        sleep 3 * $attempt;
    }
    $bgg_failed = 1;
    return;
}

sub commas
{
    my ($n) = @_;
    1 while $n =~ s/^(\d+)(\d{3})/$1,$2/;
    return $n;
}

sub ago
{
    my ($t) = @_;
    my $m = int((time - $t) / 60);
    return $m < 60 ? "$m min ago" : sprintf('%.1f hours ago', $m / 60);
}

sub game_link
{
    my ($g) = @_;
    my $year = $g->{year} ? " ($g->{year})" : '';
    return "<a href=\"$BGG/boardgame/$g->{id}\"><b>" . h($g->{name}) . "</b></a>" . h($year);
}

sub show_search_form
{
    printf <<'HTML', h($xs), h($ys);
<form method=get class=search>
<div class=row><label for=x>Game X</label>
 <input id=x name=x value="%s" placeholder="name, BGG id, or boardgamegeek.com/boardgame/... link" required></div>
<div class=row><label for=y>Game Y</label>
 <input id=y name=y value="%s" placeholder="name, BGG id, or boardgamegeek.com/boardgame/... link" required></div>
<button>Search for these games</button>
</form>
HTML
}

sub read_params
{
    my %p;
    for my $pair (split /[&;]/, $ENV{QUERY_STRING} // '')
    {
        my ($k, $v) = split /=/, $pair, 2;
        next unless defined $k && length $k;
        $v //= '';
        for ($k, $v) { tr/+/ /; s/%([0-9A-Fa-f]{2})/chr hex $1/ge; }
        utf8::decode($v);
        push @{ $p{$k} }, $v;
    }
    return %p;
}

sub trim
{
    my ($s) = @_;
    $s //= '';
    $s =~ s/^\s+|\s+$//g;
    return substr($s, 0, 200);
}

sub h
{
    my ($s) = @_;
    $s //= '';
    $s =~ s/&/&amp;/g; $s =~ s/</&lt;/g; $s =~ s/>/&gt;/g; $s =~ s/"/&quot;/g;
    return $s;
}

sub u
{
    my ($s) = @_;
    $s //= '';
    utf8::encode($s) if utf8::is_utf8($s);
    $s =~ s/([^A-Za-z0-9\-_.~])/sprintf '%%%02X', ord $1/ge;
    return $s;
}

sub page_top
{
    print <<'HTML';
<!DOCTYPE html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<script src="/js/site.js"></script>
<title>Geeklists with both games</title>
<style>
main{font:16px/1.5 system-ui,-apple-system,"Segoe UI",sans-serif;color:#222;max-width:960px;margin:10px auto 30px;padding:22px 18px;background:rgba(255,255,255,.9);border-radius:8px}
main h1{font-size:28px;line-height:1.15;margin:0 0 16px}
main h2{font-size:20px;margin:22px 0 8px}
form.search{display:grid;gap:10px;background:#fff;border:1px solid #ddd6c8;border-radius:8px;padding:16px;max-width:640px}
.row{display:grid;gap:4px}
label{font-weight:600;font-size:14px}
.chk{font-weight:normal}
input[type=text],input:not([type]){font:inherit;padding:8px 10px;border:1px solid #bbb;border-radius:6px}
button{font:inherit;background:#2d5d8a;color:#fff;border:0;border-radius:6px;font-weight:600;cursor:pointer;min-height:42px}
main table{border-collapse:collapse;width:100%;font-size:15px}
main td,main th{padding:4px 8px;border-bottom:1px solid #ddd;text-align:left;vertical-align:top}
main th{background:#f1eee6}
main td.n{text-align:right}
.err{color:#b00;font-weight:bold}
.note,.prog{color:#555}
.pick{margin-top:18px;display:grid;gap:10px}
.cols{display:grid;grid-template-columns:1fr 1fr;gap:12px}
@media (max-width:640px){.cols{grid-template-columns:1fr}}
fieldset{background:#fff;border:1px solid #ddd6c8;border-radius:8px;padding:8px 12px;margin:0;min-width:0}
legend{font-weight:600;padding:0 4px}
.cand{display:flex;align-items:center;gap:8px;font-weight:normal;padding:3px 0;border-bottom:1px solid #f0ece4}
.cand:last-child{border-bottom:0}
.cand img,.noimg{width:40px;height:40px;object-fit:cover;border-radius:4px;flex:none;background:#eee}
.yr{color:#777}
.pick button{justify-self:start;padding:0 18px}
h2.again{font-size:17px;margin-top:28px;color:#555}
</style>
</head>
<body style="background-image: url(/images/background-image.jpg);">
<center>
<table style="text-align: left; width: 100%;" border="1" cellpadding="2" cellspacing="2">
<tbody>
<tr>
<td><h1 style="text-align: center;"><a href="/"><img alt="boardspace.net" src="/images/master-logo.jpg" style="width: 600px; height: 100px; border: 0;"></a></h1></td>
<td>
<div id="google_translate_element"></div>
<script type="text/javascript">
function googleTranslateElementInit() {
new google.translate.TranslateElement({pageLanguage: 'en', layout: google.translate.TranslateElement.InlineLayout.SIMPLE}, 'google_translate_element');
}
</script>
<script type="text/javascript" src="//translate.google.com/translate_a/element.js?cb=googleTranslateElementInit">
</script>
</td>
</tr>
</tbody>
</table>
<h1 style="text-align: center;">A Place for Board Games <a href="https://www.facebook.com/pages/Boardspacenet/147924481942900" target="_new"><img src="/images/fb-like.jpg" alt="Like our facebook page" title="Like our facebook page" height="25" width="50"></a>
</h1>
</center>
<main>
<h1>Which geeklists have both X and Y?</h1>
HTML
}

sub page_bottom
{
    print qq{<p class=note>Data from <a href="$BGG">BoardGameGeek</a>. Each game's geeklists are cached for },
        int($CACHE_SECONDS / 3600), qq{ hours. <a href="/bgg/">More BGG tools</a></p>\n</main>\n</body>\n</html>\n};
}
