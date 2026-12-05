#!/usr/bin/perl
#
# variation_editor.cgi -- add and edit rows of the boardspace `variation` table.
#
#  - "drop" a game = included=0 (reversible; enums and saved games untouched)
#  - adding a game appends its `name` to the `variation` enum of ranking and
#    the selected gamerecord tables (each name = its own ranking)
#  - new 2-3 character `code` and new directory_index are allocated automatically
#  - every change is shown as SQL first, and applied only after confirmation;
#    the plan is recomputed from the live database when applied
#
#  - each applied change is appended to a changelog (JSON lines) with its
#    allocated code / directory / directory_index pinned. Make changes on the
#    local database, then paste the lines into "replay" on the live server;
#    each operation is re-planned against the live tables (never raw SQL,
#    since an enum MODIFY carries the whole value list).
#
# Login is the edit.cgi supervisor scheme (player password + supervisor
# password + is_supervisor='Yes'); $CONFIG{allow_noauth} skips it (local
# testing only).
#
use strict;
use warnings;
use CGI qw(:standard);     # gs_db.pl / common.pl use the function interface
use DBI;
use JSON::PP;
use FindBin;
use Digest::SHA ();
use Encode ();

# find cgi-bin (this script may live in cgi-bin or a subdirectory of it)
# so include.pl, tlib/gs_db.pl and Debug.pm resolve as for the other scripts
my $CGIBIN;
BEGIN
{
    ($CGIBIN) = grep { -e "$_/include.pl" } ($FindBin::Bin, "$FindBin::Bin/..");
    $CGIBIN = $FindBin::Bin unless defined $CGIBIN;
    unshift @INC, $CGIBIN;
}

our %CONFIG =
(
    allow_noauth => 0,
    about_dir    => '',     # htdocs/english; '' = ../english relative to cgi-bin
    changelog    => '',     # file to append applied operations to (JSON lines); '' = don't keep one
);
# optional override file returning a hash ref, kept outside the web tree
my $conf_file = $ENV{VARIATION_EDITOR_CONF} || '';
if ($conf_file && -r $conf_file)
{
    my $c = do $conf_file;
    die "bad config $conf_file: $@ $!" unless ref($c) eq 'HASH';
    %CONFIG = (%CONFIG, %$c);
}

my @ENUM_TABLES = qw(ranking zertz_gamerecord mp_gamerecord sp_gamerecord);
my $SELF = $ENV{SCRIPT_NAME} || 'variation_editor.cgi';
my $SESSION_SECONDS = 2 * 60 * 60;
our $SUPERVISOR;

my $q = CGI->new;
$CGI::Q = $q;              # one shared CGI object, so POST data is read once
my $dbh;

main();
exit 0;

# ------------------------------------------------------------------ main

sub main
{
    require "$CGIBIN/include.pl";
    require "$CGIBIN/tlib/gs_db.pl";
    require "$CGIBIN/tlib/common.pl";
    $dbh = &connect('variation_editor.cgi');
    if (!$dbh)
    {
        page('Error', err('Could not connect to the database.'));
        return;
    }
    $dbh->{RaiseError} = 1;
    $dbh->{PrintError} = 0;
    run_request();
    &disconnect($dbh);      # gs_db.pl bookkeeping
}

sub run_request
{
    my $action = $q->param('action') || 'list';
    my $method = $ENV{REQUEST_METHOD} || 'GET';
    if ($method eq 'POST' && !same_origin())
    {
        page('Error', err('Cross-site request refused.'));
        return;
    }
    if ($action eq 'login')
    {
        do_login();
        return;
    }
    if ($action eq 'logout')
    {
        print $q->redirect(-uri => $SELF, -status => 303, -cookie => auth_cookie('', -1));
        return;
    }
    $SUPERVISOR = current_supervisor();
    if (!defined $SUPERVISOR)
    {
        login_page('');
        return;
    }
    if ($action =~ /^(preview|apply|toggle)/ && $method ne 'POST')
    {
        page('Error', err('Changes must be submitted with POST.'));
        return;
    }

    my %dispatch =
    (
        list           => \&do_list,
        edit           => \&do_edit_form,
        preview_add    => sub { do_preview('add') },
        preview_edit   => sub { do_preview('edit') },
        preview_schema => sub { do_preview('schema') },
        apply_add      => sub { do_apply('add') },
        apply_edit     => sub { do_apply('edit') },
        apply_schema   => sub { do_apply('schema') },
        toggle         => \&do_toggle,
        replay         => \&do_replay_form,
        preview_replay => \&do_preview_replay,
        apply_replay   => \&do_apply_replay,
        changelog      => \&do_changelog,
        view_metadata  => \&do_view_metadata,
    );
    my $handler = $dispatch{$action} || \&do_list;
    $handler->();
}

# ------------------------------------------------------------------ authorization
#
# Same scheme as edit.cgi: a player with is_supervisor='Yes', that player's own
# password, and the supervisor password ($::sendmessage_password), with the
# usual ip / banner-cookie checks.  A successful login gets a signed session
# cookie; each request re-checks that the player is still a supervisor.

sub auth_key
{
    return '' if !defined $::sendmessage_password || $::sendmessage_password eq '';
    return "variation_editor:$::sendmessage_password";
}

sub auth_cookie
{
    my ($value, $expires) = @_;
    my $path = $SELF;
    return $q->cookie(-name => 've_auth', -value => $value, -path => $path,
                      -expires => ($expires < 0 ? '-1d' : "+${SESSION_SECONDS}s"),
                      -httponly => 1, -samesite => 'Strict',
                      -secure => ($ENV{HTTPS} && lc $ENV{HTTPS} ne 'off') ? 1 : 0);
}

sub sign
{
    my ($text) = @_;
    return Digest::SHA::hmac_sha256_hex($text, auth_key());
}

sub is_supervisor_name
{
    my ($name) = @_;
    my ($ok) = $dbh->selectrow_array(
        "SELECT COUNT(*) FROM players WHERE player_name = ? AND is_supervisor = 'Yes' AND locked IS NULL",
        undef, $name);
    return $ok;
}

# returns the supervisor's name, '' when allow_noauth, or undef
sub current_supervisor
{
    return '' if $CONFIG{allow_noauth};
    return undef if auth_key() eq '';
    my $c = $q->cookie('ve_auth') // '';
    my ($name, $exp, $mac) = split /\|/, $c;
    return undef unless defined $mac && $exp =~ /^\d+$/ && $exp > time;
    my $want = sign("$name|$exp");
    return undef unless length($mac) == length($want) && $mac eq $want;
    return undef unless is_supervisor_name($name);
    return $name;
}

sub do_login
{
    if (($ENV{REQUEST_METHOD} || '') ne 'POST')
    {
        login_page('');
        return;
    }
    my $name  = trim(scalar $q->param('super'));
    my $ppass = $q->param('passwd') // '';
    my $spass = $q->param('spassword') // '';
    # keep them out of gs_db.pl's showForm() logging, which masks only 'password'
    $q->delete('passwd', 'spassword');
    my $myaddr = $ENV{REMOTE_ADDR} // '';
    &bless_parameter_length($name, 20);
    if (auth_key() eq '')
    {
        login_page('Supervisor login is not configured on this server ($::sendmessage_password is empty).');
        return;
    }
    my ($issup) = $dbh->selectrow_array(
        "SELECT COUNT(*) FROM players WHERE player_name = ? AND pwhash = MD5(CONCAT(?, uid))"
        . " AND is_supervisor = 'Yes' AND locked IS NULL", undef, $name, $ppass);
    my $bannercookie = &bannerCookie();
    if ($issup && $spass eq $::sendmessage_password
        && &allow_ip_login($dbh, $myaddr) && &allow_ip_login($dbh, $bannercookie))
    {
        my $exp = time + $SESSION_SECONDS;
        my $value = "$name|$exp|" . sign("$name|$exp");
        print $q->redirect(-uri => $SELF, -status => 303, -cookie => auth_cookie($value, $exp));
        return;
    }
    # passwords are deliberately not logged
    &note_failed_login($dbh, $myaddr, "IP: variation_editor as supervisor $name");
    &note_failed_login($dbh, $bannercookie, "CK: variation_editor as supervisor $name");
    login_page('Login failed.');
}

sub login_page
{
    my ($msg) = @_;
    page('Variation editor login',
         ($msg ? err($msg) : '')
         . "<form method='post' action='" . h($SELF) . "'>"
         . "<input type='hidden' name='action' value='login'><table class='form'>"
         . row('Supervisor', "<input name='super' size='20' maxlength='25' autofocus>")
         . row('Password', "<input name='passwd' type='password' size='20' maxlength='25'>")
         . row('Supervisor password', "<input name='spassword' type='password' size='20' maxlength='25'>")
         . "</table><input type='submit' value='Log in'></form>");
}

sub same_origin
{
    my $host = $ENV{HTTP_HOST} or return 1;
    for my $h ($ENV{HTTP_ORIGIN}, $ENV{HTTP_REFERER})
    {
        next unless defined $h && length $h;
        my ($oh) = $h =~ m{^[a-z]+://([^/]+)}i;
        return 0 if defined $oh && lc($oh) ne lc($host);
    }
    return 1;
}

# ------------------------------------------------------------------ database helpers

sub variation_columns
{
    my %cols;
    my $sth = $dbh->prepare('SHOW COLUMNS FROM variation');
    $sth->execute;
    while (my $r = $sth->fetchrow_hashref)
    {
        $cols{$r->{Field}} = 1;
    }
    return \%cols;
}

sub variation_rows
{
    return $dbh->selectall_arrayref('SELECT * FROM variation ORDER BY directory_index, code',
                                    { Slice => {} });
}

sub get_variation
{
    my ($code) = @_;
    return $dbh->selectrow_hashref('SELECT * FROM variation WHERE code = ?', undef, $code);
}

# Parse the `variation` enum of a table from SHOW CREATE TABLE.
# Returns { values => [...], suffix => ' DEFAULT NULL' } or undef if the
# table or an enum column named `variation` doesn't exist.
sub enum_info
{
    my ($table) = @_;
    my $row = eval { $dbh->selectrow_arrayref("SHOW CREATE TABLE `$table`") };
    return undef unless $row;
    my ($line) = grep { /^\s*`variation`\s+enum\(/i } split /\n/, $row->[1];
    return undef unless defined $line;
    $line =~ s/,\s*$//;
    $line =~ /^\s*`variation`\s+enum\(/gci or return undef;
    my $i = pos($line);
    my $n = length $line;
    my ($inq, $cur, $end) = (0, '', undef);
    my @vals;
    while ($i < $n)
    {
        my $c = substr($line, $i, 1);
        if ($inq)
        {
            if ($c eq "'")
            {
                if (substr($line, $i + 1, 1) eq "'")
                {
                    $cur .= "'";
                    $i += 2;
                    next;
                }
                $inq = 0;
                push @vals, $cur;
            }
            elsif ($c eq "\\")
            {
                $cur .= substr($line, $i + 1, 1);
                $i++;
            }
            else
            {
                $cur .= $c;
            }
        }
        elsif ($c eq "'")
        {
            $inq = 1;
            $cur = '';
        }
        elsif ($c eq ')')
        {
            $end = $i;
            last;
        }
        $i++;
    }
    return undef unless defined $end;
    return { values => \@vals, suffix => substr($line, $end + 1) };
}

sub all_enum_info
{
    my %info;
    for my $t (@ENUM_TABLES)
    {
        my $e = enum_info($t);
        $info{$t} = $e if $e;
    }
    return \%info;
}

sub enum_sql_value
{
    my ($v) = @_;
    $v =~ s/\\/\\\\/g;
    $v =~ s/'/''/g;
    return "'$v'";
}

sub alter_enum_sql
{
    my ($table, $info, $newval) = @_;
    my $list = join(',', map { enum_sql_value($_) } @{ $info->{values} }, $newval);
    return "ALTER TABLE `$table` MODIFY `variation` enum($list)$info->{suffix}";
}

# ------------------------------------------------------------------ allocation

# gs_db.pl's gamename_to_gamecode makes master-mode codes as "M".code, so a
# code must differ from every existing code and from every "M".existing,
# and "M".code must not be an existing code. $taken holds uc existing codes.
sub code_conflict
{
    my ($code, $taken) = @_;
    my $c = uc $code;
    return 'already in use' if $taken->{$c};
    return "clashes with the master-mode code of '$1'" if $c =~ /^M(.+)$/ && $taken->{$1};
    return "its master-mode code M$c is already in use" if $taken->{"M$c"};
    return '';
}

# 2-3 character code derived from the name, unique (case-insensitively)
sub allocate_code
{
    my ($name, $rows) = @_;
    my %taken = map { (uc($_->{code}) => 1) } @$rows;
    my $lower = 0;
    my $upper = 0;
    for my $r (@$rows)
    {
        $lower++ if $r->{code} =~ /[a-z]/;
        $upper++ if $r->{code} =~ /[A-Z]/;
    }
    my @l = grep { /[A-Z0-9]/ } split //, uc $name;
    return undef unless @l;
    my $f = $l[0];
    my (@cand, %seen);
    for my $i (1 .. $#l)
    {
        push @cand, $f . $l[$i];
    }
    for my $i (1 .. $#l)
    {
        for my $j ($i + 1 .. $#l)
        {
            push @cand, $f . $l[$i] . $l[$j];
        }
    }
    for my $a ('A' .. 'Z', 0 .. 9)
    {
        for my $b ('', 'A' .. 'Z', 0 .. 9)
        {
            push @cand, $f . $a . $b;
        }
    }
    for my $c (@cand)
    {
        next if $seen{$c}++ || code_conflict($c, \%taken);
        return $lower > $upper ? lc $c : $c;
    }
    return undef;
}

sub next_directory_index
{
    my ($max) = $dbh->selectrow_array('SELECT MAX(directory_index) FROM variation');
    return ($max || 0) + 1;
}

# distinct directory/index pairs, as "dir|index" => label
sub directory_choices
{
    my ($rows) = @_;
    my %d;
    for my $r (@$rows)
    {
        next unless defined $r->{directory} && length $r->{directory};
        my $k = "$r->{directory}|" . ($r->{directory_index} // 0);
        push @{ $d{$k} }, $r->{name};
    }
    return \%d;
}

# ------------------------------------------------------------------ input

sub param_list
{
    my ($name) = @_;
    return $q->can('multi_param') ? $q->multi_param($name) : $q->param($name);
}

sub trim
{
    my ($s) = @_;
    $s = '' unless defined $s;
    $s =~ s/^\s+|\s+$//g;
    return $s;
}

# validate/normalize metadata as JSON; non-ASCII is \u-escaped so the value
# is pure ASCII and immune to the latin1 table / connection charset
sub normalize_metadata
{
    my ($raw, $errors) = @_;
    $raw = trim($raw);
    return undef if $raw eq '';
    my $data = eval { JSON::PP->new->utf8->relaxed->decode($raw) };
    if (!defined $data && $@)
    {
        my $m = $@;
        $m =~ s/ at \S+ line \d+.*//s;
        push @$errors, "metadata is not valid JSON: $m";
        return undef;
    }
    return JSON::PP->new->ascii->canonical->pretty->encode($data);
}

sub common_fields
{
    my ($in, $errors) = @_;
    my %f;
    $f{familyname}  = trim($in->{familyname});
    $f{max_players} = trim($in->{max_players});
    $f{description} = trim($in->{description});
    $f{viewer}      = trim($in->{viewer});
    $f{subvariants} = trim($in->{subvariants});
    $f{included}    = $in->{included} ? 1 : 0;
    $f{metadata}    = normalize_metadata($in->{metadata}, $errors);

    push @$errors, 'familyname is required' if $f{familyname} eq '';
    push @$errors, 'familyname is too long' if length($f{familyname}) > 100;
    push @$errors, 'max_players must be a number 1-12'
        unless $f{max_players} =~ /^\d+$/ && $f{max_players} >= 1 && $f{max_players} <= 12;
    push @$errors, 'description is too long (100 max)' if length($f{description}) > 100;
    push @$errors, 'viewer is too long (100 max)' if length($f{viewer}) > 100;
    return \%f;
}

sub input_hash
{
    my %in;
    for my $p ($q->param)
    {
        next if $p eq 'tables';
        $in{$p} = $q->param($p);
    }
    $in{tables} = [ param_list('tables') ];
    return \%in;
}

# ------------------------------------------------------------------ plans
# A plan is { errors => [], notes => [], steps => [ [sql, @binds], ... ], resolved => {} }

sub plan_add
{
    my ($in) = @_;
    my (@errors, @notes, @steps, %resolved);
    my $cols  = variation_columns();
    my $rows  = variation_rows();
    my $enums = all_enum_info();
    my $f     = common_fields($in, \@errors);

    my $name = trim($in->{name});
    my $given = trim($in->{code});
    if ($given ne '' && grep { uc $_->{code} eq uc $given && lc $_->{name} eq lc $name } @$rows)
    {
        # same code and name already present: a repeated or replayed add
        return { errors => [], notes => ["$given / $name is already present; nothing to do"],
                 steps => [], resolved => {} };
    }
    push @errors, 'name is required' if $name eq '';
    push @errors, 'name may contain only a-z 0-9 + - _ .'
        if $name ne '' && $name !~ /^[a-z0-9+\-_.]+$/;
    push @errors, "name '$name' is already used by code "
        . join(',', map { $_->{code} } grep { lc $_->{name} eq lc $name } @$rows)
        if grep { lc $_->{name} eq lc $name } @$rows;

    my $code = trim($in->{code});
    if ($code eq '')
    {
        $code = allocate_code($name, $rows) // '';
        push @errors, 'could not allocate a code' if $code eq '' && $name ne '';
        push @notes, "allocated code '$code'" if $code ne '';
    }
    else
    {
        push @errors, 'code must be 2-3 letters or digits' unless $code =~ /^[A-Za-z0-9]{2,3}$/;
        my %taken = map { (uc($_->{code}) => 1) } @$rows;
        my $why = code_conflict($code, \%taken);
        push @errors, "code '$code' $why" if $why;
    }
    $resolved{code} = $code;

    my ($dir, $dirindex);
    if (($in->{dir_mode} || 'new') eq 'shared')
    {
        my $choices = directory_choices($rows);
        my $sel = $in->{shared_directory} // '';
        if (!exists $choices->{$sel})
        {
            push @errors, 'choose an existing directory to share';
        }
        else
        {
            ($dir, $dirindex) = split /\|/, $sel, 2;
            push @notes, "shares directory '$dir' (index $dirindex) with "
                . join(', ', @{ $choices->{$sel} });
        }
    }
    else
    {
        $dir = trim($in->{new_directory});
        # site convention: /<family>/<name>games/
        $dir = "/$f->{familyname}/${name}games/" if $dir eq '';
        push @errors, 'directory must look like /family/namegames/ (letters, digits + - _ . /)'
            unless $dir =~ m{^/[A-Za-z0-9+\-_./]+/$} && $dir !~ m{\.\.|//};
        push @errors, "directory '$dir' already exists; choose 'share' to use it"
            if grep { defined $_->{directory} && lc $_->{directory} eq lc $dir } @$rows;
        my $pin = trim($in->{directory_index});
        if ($pin ne '')
        {
            # pinned by a replayed changelog entry: must still be free here
            push @errors, 'directory_index must be a number' unless $pin =~ /^\d+$/;
            push @errors, "directory_index $pin is already in use here"
                if grep { ($_->{directory_index} // -1) == $pin } @$rows;
            $dirindex = $pin;
        }
        else
        {
            $dirindex = next_directory_index();
        }
        push @notes, "new directory '$dir' with directory_index $dirindex";
    }
    $resolved{directory} = $dir;
    $resolved{directory_index} = $dirindex;

    if (!@errors)
    {
        for my $t (@{ $in->{tables} })
        {
            next unless grep { $_ eq $t } @ENUM_TABLES;
            my $e = $enums->{$t};
            if (!$e)
            {
                push @notes, "table $t has no `variation` enum here; skipped";
                next;
            }
            if (grep { $_ eq $name } @{ $e->{values} })
            {
                push @notes, "'$name' is already in the $t enum";
                next;
            }
            push @steps, [ alter_enum_sql($t, $e, $name) ];
        }
        my @c = qw(code familyname max_players name directory directory_index included viewer description);
        my @v = ($code, $f->{familyname}, $f->{max_players}, $name, $dir, $dirindex,
                 $f->{included}, $f->{viewer}, $f->{description});
        if ($cols->{subvariants})
        {
            push @c, 'subvariants';
            push @v, $f->{subvariants};
        }
        if ($cols->{metadata})
        {
            push @c, 'metadata';
            push @v, $f->{metadata};
        }
        elsif (defined $f->{metadata})
        {
            push @errors, 'the metadata column does not exist yet; add it first';
        }
        push @steps, [ 'INSERT INTO variation (' . join(',', map { "`$_`" } @c) . ') VALUES ('
                       . join(',', ('?') x @c) . ')', @v ];
    }
    return { errors => \@errors, notes => \@notes, steps => \@steps, resolved => \%resolved };
}

sub plan_edit
{
    my ($in) = @_;
    my (@errors, @notes, @steps);
    my $code = trim($in->{code});
    my $row = get_variation($code);
    return { errors => ["no variation with code '$code'"], notes => [], steps => [] } unless $row;
    my $cols  = variation_columns();
    my $enums = all_enum_info();
    if (!$in->{form})
    {
        # a replayed/hand-written edit changes only the fields it names
        $in = { %$in };
        for my $k (qw(familyname max_players description viewer subvariants included metadata))
        {
            $in->{$k} = $row->{$k} unless exists $in->{$k};
        }
    }
    my $f     = common_fields($in, \@errors);

    if (!@errors)
    {
        my @set = qw(familyname max_players included viewer description);
        push @set, 'subvariants' if $cols->{subvariants};
        if ($cols->{metadata})
        {
            push @set, 'metadata';
        }
        elsif (defined $f->{metadata})
        {
            push @errors, 'the metadata column does not exist yet; add it first';
        }
        my @changed = grep
        {
            my $old = $row->{$_};
            my $new = $f->{$_};
            (defined $old ? $old : "\0") ne (defined $new ? $new : "\0");
        } @set;
        if (@changed)
        {
            push @steps, [ 'UPDATE variation SET ' . join(', ', map { "`$_` = ?" } @changed)
                           . ' WHERE code = ?', (map { $f->{$_} } @changed), $code ];
        }
        for my $t (@{ $in->{tables} })
        {
            my $e = $enums->{$t} or next;
            next if grep { $_ eq $row->{name} } @{ $e->{values} };
            push @steps, [ alter_enum_sql($t, $e, $row->{name}) ];
        }
        push @notes, 'no changes' unless @steps;
    }
    return { errors => \@errors, notes => \@notes, steps => \@steps, resolved => {} };
}

sub plan_schema
{
    my $cols = variation_columns();
    my @steps;
    push @steps, [ 'ALTER TABLE variation ADD COLUMN `metadata` TEXT NULL' ] unless $cols->{metadata};
    return { errors => [], notes => (@steps ? [] : ['schema is up to date']), steps => \@steps, resolved => {} };
}

sub plan_included
{
    my ($in) = @_;
    my $code = trim($in->{code});
    my $row = get_variation($code);
    return { errors => ["no variation with code '$code'"], notes => [], steps => [] } unless $row;
    my $new = $in->{included} ? 1 : 0;
    return { errors => [], notes => ["$row->{name} already has included=$new"], steps => [], resolved => {} }
        if $row->{included} == $new;
    return { errors => [], notes => [],
             steps => [ [ 'UPDATE variation SET included = ? WHERE code = ?', $new, $code ] ], resolved => {} };
}

# metadata-only change: top-level keys of the given JSON object are merged into
# the row's metadata (a null value removes the key); no other column is touched
sub plan_metadata
{
    my ($in) = @_;
    my (@errors, @notes);
    my $code = trim($in->{code});
    my $row = get_variation($code);
    return { errors => ["no variation with code '$code'"], notes => [], steps => [] } unless $row;
    return { errors => ['the metadata column does not exist yet; add it first'], notes => [], steps => [] }
        unless variation_columns()->{metadata};
    my $json = JSON::PP->new->utf8->relaxed;
    my $patch = ref $in->{metadata} ? $in->{metadata} : eval { $json->decode($in->{metadata} // '') };
    return { errors => ['metadata must be a JSON object'], notes => [], steps => [] }
        unless ref $patch eq 'HASH';
    my $old = {};
    if (defined $row->{metadata} && $row->{metadata} =~ /\S/)
    {
        $old = eval { $json->decode($row->{metadata}) };
        return { errors => ["existing metadata for $code is not a JSON object; fix it with edit first"],
                 notes => [], steps => [] } unless ref $old eq 'HASH';
    }
    my %new = %$old;
    for my $k (keys %$patch)
    {
        if (defined $patch->{$k})
        {
            $new{$k} = $patch->{$k};
        }
        else
        {
            delete $new{$k};
        }
    }
    my $enc = JSON::PP->new->ascii->canonical->pretty;
    my $text = %new ? $enc->encode(\%new) : undef;
    my $oldtext = %$old ? $enc->encode($old) : undef;
    if ((defined $text ? $text : '') eq (defined $oldtext ? $oldtext : ''))
    {
        return { errors => [], notes => ["$row->{name}: metadata unchanged"], steps => [], resolved => {} };
    }
    return { errors => [], notes => [],
             steps => [ [ 'UPDATE variation SET metadata = ? WHERE code = ?', $text, $code ] ], resolved => {} };
}

sub make_plan
{
    my ($kind, $in) = @_;
    return plan_add($in)      if $kind eq 'add';
    return plan_edit($in)     if $kind eq 'edit';
    return plan_schema($in)   if $kind eq 'schema';
    return plan_included($in) if $kind eq 'included';
    return plan_metadata($in) if $kind eq 'metadata';
    return { errors => ["unknown operation '$kind'"], notes => [], steps => [], resolved => {} };
}

# run a plan's steps in order; returns (ok, \@done_sql, error_message)
sub execute_plan
{
    my ($plan) = @_;
    my @done;
    for my $step (@{ $plan->{steps} })
    {
        my ($sql, @binds) = @$step;
        my $ok = eval { $dbh->do($sql, undef, @binds); 1 };
        return (0, \@done, 'Failed: ' . step_text($step) . "\n" . ($DBI::errstr || $@)) unless $ok;
        push @done, step_text($step);
    }
    return (1, \@done, '');
}

# the replayable record of an applied operation; allocated values are pinned
sub op_record
{
    my ($kind, $in, $plan) = @_;
    my %p = %$in;
    delete $p{$_} for qw(action msg);
    if ($kind eq 'add' && $plan->{resolved}{code})
    {
        $p{code} = $plan->{resolved}{code};
        if (($in->{dir_mode} || 'new') ne 'shared')
        {
            $p{new_directory}   = $plan->{resolved}{directory};
            $p{directory_index} = $plan->{resolved}{directory_index};
        }
    }
    return { kind => $kind, params => \%p };
}

sub log_op
{
    my ($rec) = @_;
    my @t = gmtime;
    $rec->{at} = sprintf('%04d-%02d-%02dT%02d:%02d:%02dZ', $t[5] + 1900, $t[4] + 1, @t[3, 2, 1, 0]);
    $rec->{user} = $SUPERVISOR // '';
    my $line = JSON::PP->new->ascii->canonical->encode($rec);
    my $file = $CONFIG{changelog};
    if ($file)
    {
        if (open(my $fh, '>>', $file))
        {
            flock($fh, 2);
            print $fh "$line\n";
            close $fh;
        }
        else
        {
            warn "variation_editor: can't append to $file: $!";
        }
    }
    return $line;
}

sub step_text
{
    my ($step) = @_;
    my ($sql, @binds) = @$step;
    $sql =~ s/\?/@binds ? quote_or_null(shift @binds) : '?'/ge;
    return "$sql;";
}

sub quote_or_null
{
    my ($v) = @_;
    return defined $v ? $dbh->quote($v) : 'NULL';
}

# ------------------------------------------------------------------ actions

sub do_preview
{
    my ($kind) = @_;
    my $in = input_hash();
    my $plan = make_plan($kind, $in);
    my $body = plan_html($plan);
    if (!@{ $plan->{errors} } && @{ $plan->{steps} })
    {
        my %carry = %$in;
        if ($kind eq 'add')
        {
            # apply exactly what was previewed: the allocated code and directory name
            $carry{code} = $plan->{resolved}{code};
            $carry{new_directory} = $plan->{resolved}{directory}
                if ($in->{dir_mode} || 'new') ne 'shared';
        }
        $body .= "<form method='post' action='" . h($SELF) . "'>"
              . hidden_fields(\%carry, "apply_$kind")
              . "<input type='submit' value='Apply these changes'></form>";
    }
    $body .= back_link();
    page(ucfirst($kind) . ' preview', $body);
}

sub do_apply
{
    my ($kind) = @_;
    my $in = input_hash();
    my $plan = make_plan($kind, $in);
    if (@{ $plan->{errors} })
    {
        page('Not applied', plan_html($plan) . err('Nothing was changed.') . back_link());
        return;
    }
    my ($ok, $done, $e) = execute_plan($plan);
    if (!$ok)
    {
        page('Failed',
             (@$done ? '<p>Completed:</p><pre>' . h(join("\n", @$done)) . '</pre>' : '')
             . err($e)
             . '<p>Earlier steps were applied (DDL is not transactional). '
             . 'Fix the problem and preview again; completed steps will be skipped.</p>'
             . back_link());
        return;
    }
    my $logged = @$done ? log_op(op_record($kind, $in, $plan)) : '';
    page('Applied', '<pre>' . h(join("\n", @$done) || 'nothing to do') . '</pre>'
         . notes_html($plan->{notes})
         . ($logged ? '<p>Changelog entry (paste into Replay on the other server):</p><pre>'
                      . h($logged) . '</pre>' : '')
         . back_link());
}

sub do_toggle
{
    my $code = trim(scalar $q->param('code'));
    my $row = get_variation($code);
    if (!$row)
    {
        page('Error', err("no variation with code '$code'") . back_link());
        return;
    }
    my $in = { code => $code, included => $row->{included} ? 0 : 1 };
    my $plan = plan_included($in);
    my ($ok, $done, $e) = execute_plan($plan);
    if (!$ok)
    {
        page('Failed', err($e) . back_link());
        return;
    }
    log_op({ kind => 'included', params => $in });
    print $q->redirect(-uri => "$SELF?msg=" . CGI::escape("$row->{name}: included=$in->{included}"),
                       -status => 303);
}

# ------------------------------------------------------------------ replay

sub parse_ops
{
    my ($text, $errors) = @_;
    my @ops;
    my $n = 0;
    for my $line (split /\r?\n/, $text // '')
    {
        $n++;
        next if $line =~ /^\s*(#|$)/;
        my $rec = eval { JSON::PP->new->utf8->decode($line) };
        if (!$rec || ref $rec ne 'HASH' || !$rec->{kind} || ref($rec->{params} // {}) ne 'HASH')
        {
            push @$errors, "line $n is not a changelog entry";
            next;
        }
        my %in = %{ $rec->{params} // {} };
        $in{tables} = [ ref $in{tables} eq 'ARRAY' ? @{ $in{tables} } : defined $in{tables} ? ($in{tables}) : () ];
        push @ops, { line => $n, kind => $rec->{kind}, in => \%in, label => "line $n: $rec->{kind} "
                     . ($in{name} // $in{code} // '') . ($rec->{at} ? " ($rec->{at})" : '') };
    }
    return \@ops;
}

sub replay_form
{
    my ($text) = @_;
    return "<form method='post' action='" . h($SELF) . "'>"
         . "<input type='hidden' name='action' value='preview_replay'>"
         . "<p>Paste changelog lines (JSON, one per line). Each operation is re-planned against "
         . "<b>this</b> database, so enum changes use this server's current enum lists.</p>"
         . "<textarea name='ops' rows='12' cols='120'>" . h($text // '') . "</textarea><br>"
         . "<input type='submit' value='Preview'></form>";
}

sub do_replay_form
{
    page('Replay changelog', replay_form('') . back_link());
}

sub do_preview_replay
{
    my $text = $q->param('ops');
    my @errors;
    my $ops = parse_ops($text, \@errors);
    my $body = @errors ? err(join("\n", @errors)) : '';
    for my $op (@$ops)
    {
        $body .= '<h3>' . h($op->{label}) . '</h3>' . plan_html(make_plan($op->{kind}, $op->{in}));
    }
    $body .= '<p>Operations that depend on earlier ones in this batch (for example editing a game '
           . 'added above) may show errors here but succeed when applied in order.</p>'
        if @$ops > 1;
    if (!@errors && @$ops)
    {
        $body .= "<form method='post' action='" . h($SELF) . "'>"
               . "<input type='hidden' name='action' value='apply_replay'>"
               . "<input type='hidden' name='ops' value='" . h($text) . "'>"
               . "<input type='submit' value='Apply in order (stops at the first error)'></form>";
    }
    page('Replay preview', $body . replay_form($text) . back_link());
}

sub do_apply_replay
{
    my $text = $q->param('ops');
    my @errors;
    my $ops = parse_ops($text, \@errors);
    if (@errors)
    {
        page('Not applied', err(join("\n", @errors)) . back_link());
        return;
    }
    my $body = '';
    for my $op (@$ops)
    {
        my $plan = make_plan($op->{kind}, $op->{in});
        $body .= '<h3>' . h($op->{label}) . '</h3>' . notes_html($plan->{notes});
        if (@{ $plan->{errors} })
        {
            page('Replay stopped', $body . err(join("\n", @{ $plan->{errors} }))
                 . '<p>Later operations were not applied.</p>' . back_link());
            return;
        }
        my ($ok, $done, $e) = execute_plan($plan);
        $body .= '<pre>' . h(join("\n", @$done) || 'nothing to do') . '</pre>';
        if (!$ok)
        {
            page('Replay stopped', $body . err($e) . '<p>Later operations were not applied.</p>' . back_link());
            return;
        }
        log_op(op_record($op->{kind}, $op->{in}, $plan)) if @$done;
    }
    page('Replay applied', $body . back_link());
}

sub do_changelog
{
    my $file = $CONFIG{changelog};
    my $text = '';
    if ($file && open(my $fh, '<', $file))
    {
        local $/;
        $text = <$fh>;
        close $fh;
    }
    page('Changelog', ($file ? '<p>' . h($file) . '</p>' : err('no changelog file configured'))
         . "<textarea rows='20' cols='120' readonly>" . h($text) . '</textarea>' . back_link());
}

# ------------------------------------------------------------------ pages

sub do_list
{
    my $rows  = variation_rows();
    my $cols  = variation_columns();
    my $enums = all_enum_info();
    my $body  = '';
    my $msg = $q->param('msg');
    $body .= '<p class="msg">' . h($msg) . '</p>' if defined $msg;
    $body .= '<p>' . ($SUPERVISOR ne '' ? 'logged in as ' . h($SUPERVISOR)
              . " (<a href='" . h("$SELF?action=logout") . "'>log out</a>) | " : '')
          . "<a href='" . h("$SELF?action=replay") . "'>replay a changelog</a>"
          . ($CONFIG{changelog} ? " | <a href='" . h("$SELF?action=changelog") . "'>view changelog</a>" : '')
          . '</p>';

    my $schema = plan_schema();
    if (@{ $schema->{steps} })
    {
        $body .= "<form method='post' action='" . h($SELF) . "'>"
              . "<input type='hidden' name='action' value='preview_schema'>"
              . "<p>The <code>metadata</code> column doesn't exist yet. "
              . "<input type='submit' value='Add it'></p></form>";
    }

    $body .= add_form($rows, $cols);

    my %dir_index_names;
    for my $r (@$rows)
    {
        $dir_index_names{ $r->{directory_index} // 0 }{ $r->{directory} // '' } = 1;
    }

    my %numeric = (players => 1, idx => 1, metadata => 1);
    my @heads = qw(code name familyname players directory idx included);
    push @heads, 'metadata' if $cols->{metadata};
    push @heads, 'tables';
    $body .= "<h2>Variations (" . scalar(@$rows) . ")</h2>"
          . "<p><small>click a column heading to sort; click again to reverse</small></p>"
          . "<table id='vlist'><thead><tr>"
          . join('', map { "<th class='sortable' data-type='" . ($numeric{$_} ? 'num' : 'text') . "'>$_</th>" }
                     @heads)
          . '<th></th><th></th></tr></thead><tbody>';
    for my $r (@$rows)
    {
        my @in = grep { my $t = $_; grep { $_ eq $r->{name} } @{ $enums->{$t}{values} } } sort keys %$enums;
        my @warn;
        push @warn, 'not in ranking enum' if $r->{included} && $enums->{ranking} && !grep { $_ eq 'ranking' } @in;
        push @warn, 'in no gamerecord enum' if $r->{included} && !grep { /gamerecord/ } @in;
        push @warn, 'directory_index shared by different directories'
            if keys %{ $dir_index_names{ $r->{directory_index} // 0 } } > 1;
        push @warn, about_problem($r) if $r->{included} && $cols->{metadata} && about_problem($r);
        my $cls = $r->{included} ? '' : " class='excluded'";
        $body .= "<tr$cls><td>" . h($r->{code}) . '</td><td>' . h($r->{name}) . '</td><td>'
              . h($r->{familyname}) . '</td><td>' . h($r->{max_players}) . '</td><td>'
              . h($r->{directory} // '') . '</td><td>' . h($r->{directory_index} // '') . '</td><td>'
              . ($r->{included} ? 'yes' : 'no') . '</td><td>'
              . ($cols->{metadata} ? metadata_cell($r) . '</td><td>' : '')
              . h(join(' ', map { my $t = $_; $t =~ s/_gamerecord//; $t } @in))
              . (@warn ? "<br><span class='warn'>" . h(join('; ', @warn)) . '</span>' : '')
              . "</td><td><a href='" . h("$SELF?action=edit&code=" . CGI::escape($r->{code})) . "'>edit</a></td><td>"
              . "<form method='post' action='" . h($SELF) . "'>"
              . "<input type='hidden' name='action' value='toggle'>"
              . "<input type='hidden' name='code' value='" . h($r->{code}) . "'>"
              . "<input type='submit' value='" . ($r->{included} ? 'exclude' : 'include') . "'></form></td></tr>";
    }
    $body .= '</tbody></table>' . <<'JS';
<script>
(function()
{
  var table = document.getElementById("vlist");
  var heads = table.tHead.rows[0].cells;
  var state = { col: -1, dir: 1 };
  function key(row, col, type)
  {
    var t = row.cells[col].textContent.trim();
    if (type == "num") { var n = parseFloat(t); return isNaN(n) ? -Infinity : n; }
    return t.toLowerCase();
  }
  function sortBy(col, dir)
  {
    var type = heads[col].getAttribute("data-type");
    var body = table.tBodies[0];
    var rows = Array.prototype.slice.call(body.rows);
    rows.forEach(function(r, i) { r._i = i; });     // stable: ties keep current order
    rows.sort(function(a, b)
    {
      var x = key(a, col, type), y = key(b, col, type);
      return x < y ? -dir : x > y ? dir : a._i - b._i;
    });
    rows.forEach(function(r) { body.appendChild(r); });
    for (var i = 0; i < heads.length; i++)
    {
      var h = heads[i];
      if (h.className.indexOf("sortable") < 0) { continue; }
      h.setAttribute("data-arrow", i == col ? (dir > 0 ? " \u25b2" : " \u25bc") : "");
    }
    state = { col: col, dir: dir };
    try { localStorage.setItem("variation_editor_sort",
                               JSON.stringify({ name: heads[col].textContent, dir: dir })); } catch (e) {}
  }
  for (var i = 0; i < heads.length; i++)
  {
    if (heads[i].className.indexOf("sortable") < 0) { continue; }
    (function(col)
    {
      heads[col].addEventListener("click", function()
      {
        sortBy(col, state.col == col ? -state.dir : 1);
      });
    })(i);
  }
  try
  {
    var saved = JSON.parse(localStorage.getItem("variation_editor_sort") || "null");
    for (var j = 0; saved && j < heads.length; j++)
    {
      if (heads[j].className.indexOf("sortable") >= 0 && heads[j].textContent == saved.name) { sortBy(j, saved.dir); break; }
    }
  }
  catch (e) {}
})();
</script>
JS
    page('Variation editor', $body);
}

# "n items" linking to the read-only metadata view
sub metadata_cell
{
    my ($r) = @_;
    return 'none' unless defined $r->{metadata} && $r->{metadata} =~ /\S/;
    my $md = eval { JSON::PP->new->utf8->relaxed->decode($r->{metadata}) };
    return "<span class='warn'>invalid</span>" unless ref $md eq 'HASH';
    my $n = keys %$md;
    return "<a href='" . h("$SELF?action=view_metadata&code=" . CGI::escape($r->{code})) . "'>"
         . "$n item" . ($n == 1 ? '' : 's') . '</a>';
}

sub do_view_metadata
{
    my $code = trim(scalar $q->param('code'));
    my $r = get_variation($code);
    if (!$r)
    {
        page('Error', err("no variation with code '$code'") . back_link());
        return;
    }
    my $md = eval { JSON::PP->new->utf8->relaxed->decode($r->{metadata} // '') };
    my $body = '<p>' . h("$r->{code} / $r->{name} ($r->{familyname})") . ' &nbsp; '
             . "<a href='" . h("$SELF?action=edit&code=" . CGI::escape($r->{code})) . "'>edit</a></p>";
    if (ref $md ne 'HASH')
    {
        $body .= (defined $r->{metadata} && $r->{metadata} =~ /\S/)
               ? err("metadata is not a JSON object:\n$r->{metadata}") : '<p>No metadata.</p>';
        page("Metadata: $r->{name}", $body . back_link());
        return;
    }
    my $pretty = JSON::PP->new->canonical->pretty;
    $body .= "<table class='form'>";
    for my $k (sort keys %$md)
    {
        my $v = $md->{$k};
        my $shown;
        if (!ref $v)
        {
            $shown = h($v // 'null');
        }
        elsif (ref $v eq 'ARRAY' && !grep { ref } @$v)
        {
            $shown = h(join(', ', @$v));
        }
        else
        {
            $shown = '<pre>' . h($pretty->encode($v)) . '</pre>';
        }
        $body .= row($k, $shown);
    }
    $body .= '</table>' . back_link();
    # decoded JSON holds characters; the page is UTF-8 bytes
    page("Metadata: $r->{name}", Encode::encode('UTF-8', $body));
}

# included games must have an about page (metadata.about, and the file must
# exist when the about directory is reachable from here)
sub about_problem
{
    my ($r) = @_;
    my $md = eval { JSON::PP->new->utf8->relaxed->decode($r->{metadata} // '') };
    my $about = ref $md eq 'HASH' ? $md->{about} : undef;
    return 'included but no about page in metadata' unless defined $about && $about ne '';
    return "about page name '$about' looks wrong" unless $about =~ /^about_[A-Za-z0-9+\-_.]+\.html$/;
    my $dir = $CONFIG{about_dir} || "$CGIBIN/../english";
    return "$about not found" if -d $dir && !-e "$dir/$about";
    return '';
}

sub add_form
{
    my ($rows, $cols) = @_;
    my $choices = directory_choices($rows);
    my $opts = join('', map
    {
        my ($d, $i) = split /\|/, $_, 2;
        "<option value='" . h($_) . "'>" . h("$d ($i): " . join(', ', @{ $choices->{$_} })) . '</option>'
    } sort { lc $a cmp lc $b } keys %$choices);

    my $html = "<h2>Add a game</h2><form method='post' action='" . h($SELF) . "'>"
        . "<input type='hidden' name='action' value='preview_add'><table class='form'>"
        . row('name', "<input name='name' size='30'> <small>enum value / ranking key, e.g. tumbleweed</small>")
        . row('code', "<input name='code' size='4' maxlength='3'> <small>blank = allocate automatically</small>")
        . common_inputs({ max_players => 2, included => 0 }, $cols)
        . row('directory',
              "<label><input type='radio' name='dir_mode' value='new' checked> new: "
              . "<input name='new_directory' size='20'></label> <small>blank = /familyname/namegames/; next free index</small><br>"
              . "<label><input type='radio' name='dir_mode' value='shared'> share: "
              . "<select name='shared_directory'><option value=''></option>$opts</select></label>")
        . row('add name to', table_checkboxes({ ranking => 1, zertz_gamerecord => 1 }))
        . "</table><input type='submit' value='Preview'></form>"
        . <<'JS';
<script>
(function()
{
  var f = document.querySelector("input[name=name]").form;
  function sync()
  {
    var n = parseInt(f.max_players.value, 10) || 2;
    f.querySelector("[value=zertz_gamerecord]").checked = (n == 2);
    f.querySelector("[value=mp_gamerecord]").checked = (n > 2);
    var sp = f.querySelector("[value=sp_gamerecord]");
    if (sp) { sp.checked = (n == 1); }
  }
  f.max_players.addEventListener("change", sync);
  f.familyname.addEventListener("change", function()
  {
    // default to sharing the family's directory when the family already exists
    var fam = f.familyname.value.toLowerCase();
    var opts = f.shared_directory.options;
    for (var i = 0; i < opts.length; i++)
    {
      if (opts[i].value.toLowerCase().indexOf(fam + "|") == 0)
      {
        opts[i].selected = true;
        f.querySelector("[name=dir_mode][value=shared]").checked = true;
        return;
      }
    }
  });
})();
</script>
JS
    return $html;
}

sub do_edit_form
{
    my $code = trim(scalar $q->param('code'));
    my $r = get_variation($code);
    if (!$r)
    {
        page('Error', err("no variation with code '$code'") . back_link());
        return;
    }
    my $cols  = variation_columns();
    my $enums = all_enum_info();
    my %in_enum = map { my $t = $_; ($t => scalar grep { $_ eq $r->{name} } @{ $enums->{$t}{values} }) } keys %$enums;
    my $html = "<form method='post' action='" . h($SELF) . "'>"
        . "<input type='hidden' name='action' value='preview_edit'>"
        . "<input type='hidden' name='form' value='edit'>"
        . "<input type='hidden' name='code' value='" . h($r->{code}) . "'><table class='form'>"
        . row('code', h($r->{code}) . ' <small>(fixed: game record prefix)</small>')
        . row('name', h($r->{name}) . ' <small>(fixed: enum value)</small>')
        . row('directory', h(($r->{directory} // '') . ' (' . ($r->{directory_index} // '') . ')')
              . ' <small>(fixed: saved games location)</small>')
        . common_inputs($r, $cols)
        . row('in enums', table_checkboxes(\%in_enum, \%in_enum)
              . ' <small>tick to add the name where missing</small>')
        . "</table><input type='submit' value='Preview'></form>" . back_link();
    page("Edit $r->{name}", $html);
}

sub common_inputs
{
    my ($v, $cols) = @_;
    my $meta = $v->{metadata};
    my $html = row('familyname', "<input name='familyname' size='30' value='" . h($v->{familyname} // '') . "'>")
        . row('max_players', "<input name='max_players' size='3' value='" . h($v->{max_players} // 2) . "'>")
        . row('description', "<input name='description' size='60' maxlength='100' value='" . h($v->{description} // '') . "'>")
        . row('viewer', "<input name='viewer' size='60' value='" . h($v->{viewer} // '') . "'>")
        . row('included', "<input type='checkbox' name='included' value='1'" . ($v->{included} ? ' checked' : '') . '>');
    $html .= row('subvariants', "<textarea name='subvariants' rows='2' cols='70'>" . h($v->{subvariants} // '') . '</textarea>')
        if $cols->{subvariants};
    $html .= row('metadata', "<textarea name='metadata' rows='6' cols='70'>" . h($meta // '') . '</textarea>'
                 . '<br><small>JSON, e.g. {"aliases":["Go-Moku"],"bgg_id":11929,"blurb":"..."}</small>')
        if $cols->{metadata};
    return $html;
}

sub table_checkboxes
{
    my ($checked, $disabled) = @_;
    $disabled ||= {};
    my $enums = all_enum_info();
    return join(' ', map
    {
        my $t = $_;
        my $exists = $enums->{$t} ? 1 : 0;
        "<label><input type='checkbox' name='tables' value='$t'"
        . ($checked->{$t} ? ' checked' : '')
        . ($disabled->{$t} || !$exists ? ' disabled' : '') . "> $t</label>"
    } @ENUM_TABLES);
}

sub plan_html
{
    my ($plan) = @_;
    my $html = '';
    $html .= err(join("\n", @{ $plan->{errors} })) if @{ $plan->{errors} };
    $html .= notes_html($plan->{notes});
    if (@{ $plan->{steps} } && !@{ $plan->{errors} })
    {
        $html .= '<p>SQL to run, in order:</p><pre>'
              . h(join("\n\n", map { step_text($_) } @{ $plan->{steps} })) . '</pre>';
        $html .= '<p class="warn">ALTER TABLE on a large table may lock it while it is rebuilt.</p>'
            if grep { $_->[0] =~ /^ALTER TABLE `(zertz|mp|sp)_gamerecord`|^ALTER TABLE `ranking`/ } @{ $plan->{steps} };
    }
    return $html;
}

sub notes_html
{
    my ($notes) = @_;
    return '' unless @$notes;
    return '<ul>' . join('', map { '<li>' . h($_) . '</li>' } @$notes) . '</ul>';
}

sub hidden_fields
{
    my ($in, $action) = @_;
    my $html = "<input type='hidden' name='action' value='" . h($action) . "'>";
    for my $k (sort keys %$in)
    {
        next if $k eq 'action';
        my @v = ref $in->{$k} eq 'ARRAY' ? @{ $in->{$k} } : ($in->{$k});
        for my $v (@v)
        {
            next unless defined $v;
            $html .= "<input type='hidden' name='" . h($k) . "' value='" . h($v) . "'>";
        }
    }
    return $html;
}

sub row
{
    my ($label, $content) = @_;
    return "<tr><th>" . h($label) . "</th><td>$content</td></tr>";
}

sub err
{
    my ($m) = @_;
    return "<pre class='err'>" . h($m) . '</pre>';
}

sub back_link
{
    return "<p><a href='" . h($SELF) . "'>back to the list</a></p>";
}

sub h
{
    my ($s) = @_;
    $s = '' unless defined $s;
    $s =~ s/&/&amp;/g;
    $s =~ s/</&lt;/g;
    $s =~ s/>/&gt;/g;
    $s =~ s/'/&#39;/g;
    $s =~ s/"/&quot;/g;
    return $s;
}

sub page
{
    my ($title, $body) = @_;
    print $q->header(-type => 'text/html', -charset => 'utf-8');
    print <<"HTML";
<!DOCTYPE html>
<html><head><meta charset="utf-8"><title>@{[ h($title) ]}</title>
<style>
body { font-family: sans-serif; margin: 1em 2em; }
table { border-collapse: collapse; }
td, th { border: 1px solid #ccc; padding: 2px 6px; vertical-align: top; text-align: left; }
table.form th { background: #f4f4f4; }
tr.excluded td { color: #999; }
td form { margin: 0; }
th.sortable { cursor: pointer; user-select: none; }
th.sortable:hover { background: #eef; }
th.sortable::after { content: attr(data-arrow); }
.warn { color: #b60; }
.err { color: #c00; white-space: pre-wrap; }
.msg { color: #060; }
pre { background: #f8f8f8; padding: 6px; white-space: pre-wrap; }
</style></head><body><h1>@{[ h($title) ]}</h1>
$body
</body></html>
HTML
}
