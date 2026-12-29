package io.roadstream.api.access;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class ClientAddressTest {

	@ParameterizedTest
	@CsvSource({
			"203.0.113.7, 203.0.113.7",
			"::ffff:203.0.113.7, 203.0.113.7",
			"2001:db8:1:2::1, 20010db800010002/64",
			"2001:0db8:0001:0002:ffff:ffff:ffff:ffff, 20010db800010002/64",
			"2001:db8:1:3::1, 20010db800010003/64",
			"fe80::1%eth0, fe80000000000000/64",
			"::1, 0000000000000000/64" })
	void ipv6IsCountedByItsFirst64Bits(String address, String group) {
		assertThat(ClientAddress.group(address)).isEqualTo(group);
	}

	@ParameterizedTest
	@NullSource
	@ValueSource(strings = { "", "example.com", "1.2.3", "abc:example.com", ":::::", "2001:db8::1::2" })
	void anythingElseSharesOneGroup(String address) {
		assertThat(ClientAddress.group(address)).isEqualTo("unknown");
	}

	@Test
	void veryLongTextIsNotKept() {
		assertThat(ClientAddress.group("1".repeat(8_000))).isEqualTo("unknown");
	}
}
