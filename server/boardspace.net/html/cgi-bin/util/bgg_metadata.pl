#!/usr/bin/perl
#
# bgg_metadata.pl -- fetch BoardGameGeek facts for the included games and
# write variation_editor replay lines that set metadata.bgg for each of them.
#
#   cd cgi-bin/util
#   perl bgg_metadata.pl > bgg_updates.jsonl        (progress goes to stderr)
#
# then paste bgg_updates.jsonl into "replay a changelog" in variation_editor.cgi.
# Each line replaces only the "bgg" key of a game's metadata, so curated keys
# (blurb, aliases, designer...) are untouched, and re-running refreshes it.
#
# Uses the application token $::bgg_metadata from secrets.pl (via include.pl),
# or BGG_METADATA_TOKEN in the environment.  Requests: /xmlapi2/thing, 20 ids
# per request, 5 seconds apart.  BGG data is for internal, non-commercial use:
# ranking keywords and checking aliases, not for republishing.
#
use strict;
use warnings;
use FindBin;
use HTTP::Tiny;
use JSON::PP;
use Encode qw(decode);

my $CGIBIN;
BEGIN
{
    ($CGIBIN) = grep { -e "$_/include.pl" } ($FindBin::Bin, "$FindBin::Bin/..");
    $CGIBIN = $FindBin::Bin unless defined $CGIBIN;
    unshift @INC, $CGIBIN;
}

my $BGG   = $ENV{BGG_BASE} || 'https://boardgamegeek.com';
my $BATCH = 20;
my $DELAY = defined $ENV{BGG_DELAY} ? $ENV{BGG_DELAY} : 5;

$| = 1;
my $http = HTTP::Tiny->new(agent => 'boardspace-bgg-metadata', timeout => 60);
my $json = JSON::PP->new->utf8->relaxed;
my $out  = JSON::PP->new->ascii->canonical;

main();
exit 0;

sub main
{
    require "$CGIBIN/include.pl";
    require "$CGIBIN/tlib/gs_db.pl";
    my $token = $ENV{BGG_METADATA_TOKEN} || do { no warnings 'once'; $::bgg_metadata };
    die "no BGG token: set \$bgg_metadata in secrets.pl or BGG_METADATA_TOKEN\n" unless $token;

    my $dbh = &connect('bgg_metadata.pl') or die "can't connect to the database\n";
    $dbh->{RaiseError} = 1;
    my $rows = $dbh->selectall_arrayref(
        'SELECT code, name, metadata FROM variation WHERE included = 1 ORDER BY name', { Slice => {} });
    &disconnect($dbh);

    my (%codes_for, @missing);
    for my $r (@$rows)
    {
        my $md = eval { $json->decode($r->{metadata} // '') };
        my $id = ref $md eq 'HASH' ? $md->{bgg_id} : undef;
        if (defined $id && $id =~ /^\d+$/)
        {
            push @{ $codes_for{$id} }, $r->{code};
        }
        else
        {
            push @missing, $r->{name};
        }
    }
    my @ids = sort { $a <=> $b } keys %codes_for;
    printf STDERR "%d included games, %d distinct BGG ids, %d without bgg_id%s\n",
        scalar(@$rows), scalar(@ids), scalar(@missing), (@missing ? ': ' . join(' ', @missing) : '');

    my %facts;
    while (my @batch = splice(@ids, 0, $BATCH))
    {
        my $xml = fetch_things($token, \@batch);
        my $found = parse_things($xml, \%facts);
        printf STDERR "  ids %d..%d: %d items\n", $batch[0], $batch[-1], $found;
        sleep $DELAY if @ids;
    }

    my @t = gmtime;
    my $today = sprintf('%04d-%02d-%02d', $t[5] + 1900, $t[4] + 1, $t[3]);
    my $n = 0;
    for my $id (sort { $a <=> $b } keys %codes_for)
    {
        my $f = $facts{$id};
        if (!$f)
        {
            print STDERR "  WARNING: BGG returned nothing for id $id (" . join(',', @{ $codes_for{$id} }) . ")\n";
            next;
        }
        $f->{fetched} = $today;
        for my $code (@{ $codes_for{$id} })
        {
            print $out->encode({ kind => 'metadata', params => { code => $code, metadata => { bgg => $f } } }), "\n";
            $n++;
        }
    }
    print STDERR "$n replay lines written\n";
}

sub fetch_things
{
    my ($token, $ids) = @_;
    my $url = "$BGG/xmlapi2/thing?stats=1&id=" . join(',', @$ids);
    for my $attempt (1 .. 5)
    {
        my $r = $http->get($url, { headers => { 'Authorization' => "Bearer $token",
                                                'Accept' => 'application/xml' } });
        # 202 = request queued; 429 / 5xx = throttled or busy: wait and retry
        if ($r->{success} && $r->{status} == 200 && $r->{content} =~ /<items\b/)
        {
            return decode('UTF-8', $r->{content});
        }
        die "BGG refused the request ($r->{status} $r->{reason}); check the token\n"
            if $r->{status} == 401 || $r->{status} == 403;
        print STDERR "  BGG $r->{status} $r->{reason}; retrying\n";
        sleep 5 * $attempt;
    }
    die "BGG did not answer for ids @$ids\n";
}

# returns the number of items parsed; fills $facts->{id}
sub parse_things
{
    my ($xml, $facts) = @_;
    my $n = 0;
    while ($xml =~ m{<item\b([^>]*)>(.*?)</item>}gs)
    {
        my ($attrs, $body) = ($1, $2);
        my ($id) = $attrs =~ /\bid="(\d+)"/ or next;
        my ($type) = $attrs =~ /\btype="([^"]*)"/;
        my (%f, @alt);
        $f{type} = $type if defined $type && $type ne 'boardgame';
        while ($body =~ m{<name\b([^>]*)/?>}g)
        {
            my $a = $1;
            my ($nt) = $a =~ /\btype="([^"]*)"/;
            my ($v)  = $a =~ /\bvalue="([^"]*)"/;
            next unless defined $v;
            $v = unxml($v);
            if (($nt // '') eq 'primary')
            {
                $f{name} = $v;
            }
            else
            {
                push @alt, $v;
            }
        }
        $f{alternate_names} = \@alt if @alt;
        $f{year} = $1 + 0 if $body =~ m{<yearpublished\b[^>]*\bvalue="(-?\d+)"} && $1 != 0;
        my @designers;
        while ($body =~ m{<link\b([^>]*)/?>}g)
        {
            my $a = $1;
            next unless $a =~ /\btype="boardgamedesigner"/;
            my ($v) = $a =~ /\bvalue="([^"]*)"/;
            push @designers, unxml($v) if defined $v && $v ne '(Uncredited)';
        }
        $f{designers} = \@designers if @designers;
        $f{users_rated} = $1 + 0 if $body =~ m{<usersrated\b[^>]*\bvalue="(\d+)"};
        while ($body =~ m{<rank\b([^>]*)/?>}g)
        {
            my $a = $1;
            my ($rn) = $a =~ /\bname="([^"]*)"/;
            my ($rv) = $a =~ /\bvalue="(\d+)"/;
            next unless defined $rn && defined $rv;
            $f{rank} = $rv + 0 if $rn eq 'boardgame';
            $f{abstracts_rank} = $rv + 0 if $rn eq 'abstracts';
        }
        $f{id} = $id + 0;
        $facts->{$id} = \%f;
        $n++;
    }
    return $n;
}

sub unxml
{
    my ($s) = @_;
    $s =~ s/&#x([0-9a-fA-F]+);/chr(hex $1)/ge;
    $s =~ s/&#(\d+);/chr($1)/ge;
    $s =~ s/&quot;/"/g;
    $s =~ s/&apos;/'/g;
    $s =~ s/&lt;/</g;
    $s =~ s/&gt;/>/g;
    $s =~ s/&amp;/&/g;
    # BGG sometimes double-escapes (&amp;#039;): decode numeric entities again
    $s =~ s/&#x([0-9a-fA-F]+);/chr(hex $1)/ge;
    $s =~ s/&#(\d+);/chr($1)/ge;
    return $s;
}
