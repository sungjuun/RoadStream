package io.roadstream.api.access;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.regex.Pattern;

/** 접속 주소를 세는 단위로 바꾼다. */
final class ClientAddress {

	/** 주소가 아닌 글자를 이름으로 여겨 DNS 에 묻지 않도록, 숫자로 된 주소만 받는다. */
	private static final Pattern IPV4 = Pattern.compile("[0-9]{1,3}(\\.[0-9]{1,3}){3}");
	private static final Pattern IPV6 = Pattern.compile("[0-9a-fA-F]{0,4}:[0-9a-fA-F:.]{1,45}");

	private static final String UNKNOWN = "unknown";

	private ClientAddress() {
	}

	/**
	 * IPv4 는 주소 그대로, IPv6 는 앞 64비트만 쓴다. IPv6 는 보통 한 집에 뒤 64비트를 통째로 주므로, 주소 그대로 세면 한 사람이
	 * 주소를 바꿔 가며 끝없이 부를 수 있다.
	 */
	static String group(String address) {
		if (address == null) {
			return UNKNOWN;
		}
		if (IPV4.matcher(address).matches()) {
			return address;
		}
		int zone = address.indexOf('%'); // fe80::1%eth0 의 %eth0 은 어느 랜카드인지다
		String plain = zone < 0 ? address : address.substring(0, zone);
		if (!IPV6.matcher(plain).matches()) {
			return UNKNOWN;
		}
		try {
			InetAddress parsed = InetAddress.getByName(plain);
			return parsed instanceof Inet6Address
					? HexFormat.of().formatHex(Arrays.copyOf(parsed.getAddress(), 8)) + "/64"
					: parsed.getHostAddress(); // ::ffff:1.2.3.4 는 IPv4 다
		} catch (UnknownHostException e) {
			return UNKNOWN;
		}
	}
}
