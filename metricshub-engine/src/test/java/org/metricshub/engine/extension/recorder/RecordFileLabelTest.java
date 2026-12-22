package org.metricshub.engine.extension.recorder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class RecordFileLabelTest {

	@ParameterizedTest
	@CsvSource(
		delimiter = '~',
		quoteCharacter = '^',
		value = {
			"/usr/lpp/diagnostics/bin/usysfault ~ usysfault",
			"nvidia-smi -q ~ nvidia-smi",
			"${sudo::/usr/sbin/smartctl} -a /dev/sda -d sat ~ smartctl",
			"PATH=$PATH:/usr/local/bin;export PATH;${sudo::ipmitool} -I open fru ~ ipmitool",
			"PATH=$PATH:/usr/local/bin;export PATH;ipmitool -I open fru ~ ipmitool",
			"if [ -e /sys/class/net/'eno1'/device ]; then ${sudo::/usr/sbin/ethtool} 'eno1'; fi ~ ethtool",
			"printf '%s\\n' 'eno1; secret'; /sbin/ip -s link show dev 'eno1' ~ ip",
			"if /usr/sbin/ifconfig e1000g1; then /usr/bin/echo; fi ~ ifconfig",
			"for p in one two; do lsiutil -p$p; done ~ lsiutil",
			"/bin/sh ${file::4} /dev/sde ~ sh",
			"${file::1} %{USERNAME} %{PASSWORD} auunitinfo ~ script",
			"C:\\HP\\hpssacli.exe ctrl all show ~ hpssacli-exe",
			"\"C:\\Program Files\\HP\\hpssacli.exe\" ctrl all show ~ hpssacli-exe",
			"naviseccli -User admin -Password secret -Address toland getagent ~ naviseccli",
			"echo secret | openssl s_client -connect toland:443 ~ openssl",
			"PW='my secret; secret two' mysql -u root ~ mysql",
			"PW=\"it's a secret; secret two\" mysql -u root ~ mysql",
			"export PW=my\\;secret; mysql -u root ~ mysql",
			"X=$(login $(host) secret; secret two); mysql ~ command",
			"echo \"$(login \"a; secret two\")\"; mysql ~ command",
			"cd /tmp # don't; echo 'a; secret two' ~ command",
			"echo 'unbalanced; secret two ~ command",
			"%{HOSTNAME} ~ command",
			"10.0.0.1 ~ command",
			"cd /tmp ~ command" }
	)
	void testOfCommand(final String commandLine, final String expected) {
		assertEquals(expected, RecordFileLabel.ofCommand(commandLine));
	}

	@Test
	void testOfCommandWithoutProgram() {
		assertEquals("command", RecordFileLabel.ofCommand(null));
		assertEquals("command", RecordFileLabel.ofCommand(""));
		assertEquals("command", RecordFileLabel.ofCommand(";;"));
	}

	@Test
	void testOfCommandWithLongQuotedScript() {
		assertEquals("ls", RecordFileLabel.ofCommand("echo \"" + "a;b ".repeat(50_000) + "\"; ls"));
	}

	@ParameterizedTest
	@CsvSource(
		delimiter = '~',
		value = {
			"/api/rest/filesystems ~ api-rest-filesystems",
			"api/rest/filesystems/ ~ api-rest-filesystems",
			"/redfish/v1/Systems/1/EthernetInterfaces/2 ~ redfish-v1-systems-ethernetinterfaces",
			"/ ~ http",
			"/monitor/status.xml ~ monitor-status-xml",
			// Query string and fragment
			"api/cluster?user=bob&token=/abc/secret ~ api-cluster",
			"/api/cluster#secret ~ api-cluster",
			// Hosts
			"https://bob:secret@toland/api/cluster ~ api-cluster",
			"//toland/api/cluster ~ api-cluster",
			"/api/hosts/toland/disks ~ api-hosts-disks",
			"/api/hosts//toland/disks ~ api-hosts-disks",
			"/api/server/toland ~ api-server",
			"/api/ping/toland.example.com/10.0.0.1 ~ api-ping",
			"/api/ping/%{HOSTNAME} ~ api-ping",
			// Credentials and tokens
			"/api/login/admin/secret ~ api-login",
			"/api/login/%{SHA256_AUTH} ~ api-login",
			"/redfish/v1/SessionService/Sessions/abcdef ~ redfish-v1-sessionservice",
			"/api/data/0123456789abcdef0123456789abcdef ~ api-data",
			"/api/data/eyJhbGciOiJIUzI.eyJzdWIiOiI.SflKxwRJ ~ api-data",
			"/api/data/abcdefghijklmnopqrstuvwxyzabcdefghijklmnop ~ api-data",
			"/api/data;jsessionid=secret ~ api" }
	)
	void testOfHttpRequestWithPath(final String path, final String expected) {
		assertEquals(expected, RecordFileLabel.ofHttpRequest(path, null));
		assertEquals(expected, RecordFileLabel.ofHttpRequest(path, "https://toland/other"));
	}

	@Test
	void testOfHttpRequestWithUrl() {
		assertEquals("api-cluster", RecordFileLabel.ofHttpRequest(null, "https://toland:8443/api/cluster?token=secret"));
		assertEquals("api-cluster", RecordFileLabel.ofHttpRequest(" ", "https://%{HOSTNAME}/api/cluster"));
		assertEquals("http", RecordFileLabel.ofHttpRequest(null, "https://toland"));
		assertEquals("http", RecordFileLabel.ofHttpRequest(null, "toland/api/cluster"));
		assertEquals("http", RecordFileLabel.ofHttpRequest(null, null));
	}

	@ParameterizedTest
	@CsvSource(
		delimiter = '~',
		quoteCharacter = '^',
		value = {
			"SELECT Index,Size FROM Win32_DiskDrive ~ win32_diskdrive",
			"SELECT a FROM information_schema.tables WHERE x = 'secret' ~ tables",
			"select * from [toland].[db].[dbo].[orders] ~ orders",
			"SELECT * FROM `db`.`orders` ~ orders",
			"SELECT * FROM (SELECT a FROM v$session) s ~ v-session",
			"SELECT 'it''s from secret' FROM users ~ select",
			"SELECT 'it\\'s from secret' FROM users ~ select",
			"SELECT 'a' AS x FROM users ~ users",
			"SELECT @@version_comment ~ select",
			"SHOW GLOBAL STATUS; ~ show",
			"ALTER USER bob IDENTIFIED BY 'secret' ~ alter" }
	)
	void testOfQuery(final String query, final String expected) {
		assertEquals(expected, RecordFileLabel.ofQuery(query));
	}

	@Test
	void testOfQueryOnSeveralLines() {
		assertEquals("orders", RecordFileLabel.ofQuery("\nSELECT a\nFROM\n\torders\nWHERE x = 'secret'"));
	}

	@Test
	void testOfQueryWithoutQuery() {
		assertEquals("query", RecordFileLabel.ofQuery(null));
		assertEquals("query", RecordFileLabel.ofQuery(""));
	}

	@ParameterizedTest
	@CsvSource(
		delimiter = '~',
		quoteCharacter = '^',
		value = {
			"org.apache.cassandra.metrics:type=ClientRequest,scope=Write,name=Latency ~ clientrequest-latency",
			"java.lang:type=Memory ~ memory",
			"Catalina:type=Host,host=toland ~ host",
			"Catalina:type=ThreadPool,name=\"http-nio-10.0.0.1-8080\" ~ threadpool",
			"com.example:type=* ~ mbean",
			"* ~ mbean" }
	)
	void testOfObjectName(final String objectName, final String expected) {
		assertEquals(expected, RecordFileLabel.ofObjectName(objectName));
	}

	@Test
	void testOfObjectNameWithoutObjectName() {
		assertEquals("mbean", RecordFileLabel.ofObjectName(null));
	}

	@Test
	void testOfIpmiRequest() {
		assertEquals("getsensors", RecordFileLabel.ofIpmiRequest("GetSensors", null));
		assertEquals("raw-06-01", RecordFileLabel.ofIpmiRequest("Raw", "06 01"));
		// Set User Password: the password follows the command number
		assertEquals("raw-06-47", RecordFileLabel.ofIpmiRequest("Raw", "06 47 02 02 73 65 63 72 65 74"));
	}

	@Test
	void testToLabelLongInput() {
		final String label = RecordFileLabel.toLabel("abcdefghi/".repeat(100), "default");

		assertTrue(label.length() <= RecordFileLabel.MAX_LENGTH, label);
		assertTrue(label.startsWith("abcdefghi-abcdefghi-"), label);
		assertFalse(label.endsWith("-"), label);
	}

	@ParameterizedTest
	@ValueSource(strings = { "", " ", "..", "<>:\"/\\|?*", "\0\t\n", "é漢字" })
	void testToLabelWithoutValidCharacter(final String text) {
		assertEquals("default", RecordFileLabel.toLabel(text, "default"));
	}

	@Test
	void testToLabelSpecialCharacters() {
		assertEquals("a-b_c-d", RecordFileLabel.toLabel("..\\A<>:\"/|?* b_C\0é d.", "default"));
	}
}
