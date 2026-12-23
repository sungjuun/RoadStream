package io.roadstream.matcher.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.roadstream.matcher.network.PostgisNetworkReader;
import io.roadstream.matcher.network.RoadNetwork;

/** 시작할 때 도로망을 한 번 읽어 메모리에 둔다. 점마다 DB 에 묻지 않으므로 이후 DB 가 멈춰도 매칭은 계속된다. */
@Configuration(proxyBeanMethods = false)
public class NetworkConfig {

	private static final Logger log = LoggerFactory.getLogger(NetworkConfig.class);

	@Bean
	RoadNetwork roadNetwork(MatcherProperties props) {
		MatcherProperties.Network db = props.network();
		RoadNetwork network = RoadNetwork.of(PostgisNetworkReader.read(db.url(), db.username(), db.password()));
		log.info("도로망을 읽었다: 링크 {}개, 총 {}km", network.links().size(),
				Math.round(network.links().stream().mapToDouble(l -> l.length()).sum() / 1000));
		return network;
	}
}
