#-----------------------------------------------------------
# shareaza.pl
# Plugin for Registry Ripper; dumps the Shareaza (P2P client)
# settings of an NTUSER.DAT hive, recursively, under
# Software\Shareaza\Shareaza. Of forensic interest:
#   Search               - search history (what the user looked for)
#   Downloads            - complete/incomplete download folders
#   Community            - shared folders / served files
#   Connection, Gnutella..., etc. - other client settings
# All subkeys and values are listed, with LastWrite times.
#
# Change history
#   20260101 - created for IPED
#
# Distributed with IPED (https://github.com/sepinf-inc/IPED)
#-----------------------------------------------------------
package shareaza;
use strict;

my %config = (hive          => "NTUSER\.DAT",
              hasShortDescr => 1,
              hasDescr      => 0,
              hasRefs       => 0,
              osmask        => 22,
              version       => 20260101);

sub getConfig{return %config}
sub getShortDescr {
	return "Gets Shareaza P2P client keys (searches, downloads, shared folders)";
}
sub getDescr{}
sub getRefs {}
sub getHive {return $config{hive};}
sub getVersion {return $config{version};}

my $VERSION = getVersion();

# Software paths where Shareaza may keep its settings
my @paths = ('Software\Shareaza\Shareaza',
             'Software\Wow6432Node\Shareaza\Shareaza');

sub pluginmain {
	my $class = shift;
	my $file = shift;
	my $reg = Parse::Win32Registry->new($file);
	my $root_key = $reg->get_root_key;
	::logMsg("Launching shareaza v.".$VERSION);
	::rptMsg("shareaza v.".$VERSION); # banner
	::rptMsg("(".getHive().") ".getShortDescr()."\n"); # banner

	my $found = 0;
	foreach my $key_path (@paths) {
		my $key = $root_key->get_subkey($key_path);
		next unless (defined $key);
		$found = 1;
		dumpKey($key, $key_path);
	}
	::rptMsg("Shareaza keys not found.") unless ($found);
}

sub dumpKey {
	my ($key, $path) = @_;
	::rptMsg($path);
	::rptMsg("LastWrite time: ".::getDateFromEpoch($key->get_timestamp())."Z");

	my @vals = $key->get_list_of_values();
	foreach my $v (sort {$a->get_name() cmp $b->get_name()} @vals) {
		my $name = $v->get_name();
		$name = "(Default)" if ($name eq "");
		::rptMsg(sprintf "  %-30s %s", $name, formatValue($v));
	}
	::rptMsg("");

	my @subkeys = $key->get_list_of_subkeys();
	foreach my $s (sort {$a->get_name() cmp $b->get_name()} @subkeys) {
		dumpKey($s, $path."\\".$s->get_name());
	}
}

sub formatValue {
	my $v = shift;
	my $type = $v->get_type();
	my $data = $v->get_data();
	$data = "" unless (defined $data);
	# 1 = REG_SZ, 2 = REG_EXPAND_SZ, 4 = REG_DWORD, 7 = REG_MULTI_SZ
	if ($type == 4) {
		return sprintf("0x%08x (%d)", $data, $data);
	}
	elsif ($type == 1 || $type == 2) {
		$data =~ s/\0//g;
		return $data;
	}
	elsif ($type == 7) {
		# in scalar context get_data joins the strings with spaces
		my @list = $v->get_data();
		return join(" | ", @list);
	}
	# binary and others: hex dump, truncated
	my $len = length($data);
	my $hex = unpack("H*", substr($data, 0, 64));
	return "[".$len." bytes] ".$hex.($len > 64 ? "..." : "");
}

1;
