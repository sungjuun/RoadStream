package io.roadstream.collector.publish;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.DescribeClusterOptions;
import org.apache.kafka.clients.admin.DescribeClusterResult;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.health.contributor.AbstractHealthIndicator;
import org.springframework.boot.health.contributor.Health;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.stereotype.Component;

/**
 * Kafka 연결 상태. readiness 그룹에 넣어(application.yml), Kafka 에 붙지 못하면 readiness 가 503(DOWN)이 된다.
 * 빈 이름이 "kafka" 라서 /actuator/health 에 "kafka" 항목으로 보인다.
 *
 * <p>컨테이너 상태 확인이 10초마다 부르므로 AdminClient 하나를 계속 쓴다. 매번 새로 만들면 연결을 다시 맺고
 * 설정 전체가 로그에 찍혀 한 번에 100줄 넘게 쌓인다.
 */
@Component("kafka")
public class KafkaHealthIndicator extends AbstractHealthIndicator implements DisposableBean {

	private static final int TIMEOUT_MS = 3000;

	private final KafkaAdmin admin;
	private AdminClient client;

	public KafkaHealthIndicator(KafkaAdmin admin) {
		super("Kafka 상태 확인 실패");
		this.admin = admin;
	}

	@Override
	protected void doHealthCheck(Health.Builder builder) throws Exception {
		DescribeClusterResult cluster = client().describeCluster(new DescribeClusterOptions().timeoutMs(TIMEOUT_MS));
		builder.up()
				.withDetail("clusterId", cluster.clusterId().get(TIMEOUT_MS, TimeUnit.MILLISECONDS))
				.withDetail("brokers", cluster.nodes().get(TIMEOUT_MS, TimeUnit.MILLISECONDS).size());
	}

	/** 처음 확인할 때 만든다. 생성자에서 만들면 Kafka 주소를 못 찾는 것만으로 수집기가 뜨지 못한다. */
	private synchronized AdminClient client() {
		if (client == null) {
			client = AdminClient.create(admin.getConfigurationProperties());
		}
		return client;
	}

	@Override
	public synchronized void destroy() {
		if (client != null) {
			client.close(Duration.ofSeconds(1));
		}
	}
}
