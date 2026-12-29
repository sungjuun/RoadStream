package io.roadstream.aggregator.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.roadstream.aggregator.config.AggregatorProperties;
import io.roadstream.aggregator.metrics.HistoryMetrics;
import io.roadstream.aggregator.stream.LinkSpeed;

/** 달마다 나눈 이력 표: 달이 바뀔 때, 지난 달을 지울 때, 나누기 전의 표를 옮길 때. 진짜 PostgreSQL 을 띄우므로 Docker 가 필요하다. */
@Testcontainers
class HistoryMonthsTest {

	/** 달마다 나누기 전(7주차까지)의 표. */
	private static final String OLD_TABLE = """
			CREATE TABLE link_speed_5m (
			    link_id text NOT NULL, window_start timestamptz NOT NULL, speed_kmh double precision NOT NULL,
			    vehicle_count integer NOT NULL, point_count integer NOT NULL, updated_at timestamptz NOT NULL DEFAULT now(),
			    PRIMARY KEY (link_id, window_start));
			CREATE INDEX link_speed_5m_window_idx ON link_speed_5m (window_start);
			""";
	private static final String CHECKSUM = "SELECT count(*) || ' ' || sum(hashtextextended(t::text, 0)::numeric) FROM link_speed_5m t";

	@Container
	static final GenericContainer<?> POSTGRES = new GenericContainer<>(DockerImageName.parse("postgis/postgis:16-3.5"))
			.withEnv("POSTGRES_PASSWORD", "test-only")
			.withExposedPorts(5432)
			.waitingFor(Wait.forLogMessage(".*database system is ready to accept connections.*\\n", 2));

	final JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
			"jdbc:postgresql://" + POSTGRES.getHost() + ":" + POSTGRES.getMappedPort(5432) + "/postgres", "postgres", "test-only"));
	final SimpleMeterRegistry registry = new SimpleMeterRegistry();

	@BeforeEach
	void emptyDatabase() {
		jdbc.execute("DROP SCHEMA public CASCADE; CREATE SCHEMA public");
	}

	// ── 저장 ──────────────────────────────────────────────────────────────────────────────────────

	@Test
	void monthsAreSplitAtMidnightInKorea() {
		assertThat(HistoryMonths.monthOf(ms("2026-12-31T23:55:00+09:00"))).isEqualTo(YearMonth.of(2026, 12));
		assertThat(HistoryMonths.monthOf(ms("2027-01-01T00:00:00+09:00"))).isEqualTo(YearMonth.of(2027, 1));
	}

	@Test
	void batchAcrossNewYearIsStoredEvenWhenNoTableWasPrepared() throws Exception {
		createTable();
		store("2030-01-01T00:06:00+09:00").write(List.of(speed("A", "2029-12-31T23:55:00+09:00"), speed("A", "2030-01-01T00:00:00+09:00")));

		assertThat(rowsPerTable()).containsEntry("link_speed_5m_202912", 1L).containsEntry("link_speed_5m_203001", 1L);
	}

	@Test
	void valuesOutsideTheKeptMonthsAreSkippedAndDoNotBlockTheRest() throws Exception {
		createTable();
		store("2030-01-15T12:00:00+09:00").write(List.of(
				speed("A", "2028-12-31T23:55:00+09:00"), // 14달 전. 이미 지운 달이다
				speed("A", "2029-01-01T00:00:00+09:00"), // 13달째. 아직 보관하는 달이다
				speed("A", "2030-01-15T11:50:00+09:00"),
				speed("A", "2030-03-01T00:00:00+09:00"))); // 다음 달보다 멀다. 시각이 틀린 값이다

		assertThat(jdbc.queryForObject("SELECT count(*) FROM link_speed_5m", Integer.class)).isEqualTo(2);
		assertThat(rowsPerTable()).doesNotContainKeys("link_speed_5m_202812", "link_speed_5m_203003");
		assertThat(registry.get("roadstream.history.skipped").counter().count()).isEqualTo(2);
	}

	@Test
	void tableThatDisappearedIsMadeAgainOnTheNextTry() throws Exception {
		createTable();
		SpeedHistoryStore store = store("2030-01-15T12:00:00+09:00");
		List<LinkSpeed> speeds = List.of(speed("A", "2030-01-15T11:50:00+09:00"));
		store.write(speeds);
		jdbc.execute("DROP TABLE link_speed_5m_203001");

		assertThatThrownBy(() -> store.write(speeds)).isInstanceOf(DataAccessException.class);
		store.write(speeds); // 실패한 묶음은 5초 뒤에 다시 쓴다(StoreConfig)
		assertThat(rowsPerTable()).containsEntry("link_speed_5m_203001", 1L);
	}

	@Test
	void sameMonthCanBeMadeByManyAtOnce() throws Exception {
		createTable();
		ExecutorService pool = Executors.newFixedThreadPool(4);
		try {
			for (int month = 1; month <= 6; month++) {
				String start = "2031-0" + month + "-01T00:00:00+09:00";
				Callable<Boolean> make = () -> jdbc.queryForObject("SELECT ensure_link_speed_month(?::timestamptz)", Boolean.class, start);
				List<Boolean> made = new ArrayList<>();
				for (Future<Boolean> result : pool.invokeAll(List.of(make, make, make, make))) {
					made.add(result.get());
				}
				assertThat(made).containsOnlyOnce(true);
			}
		} finally {
			pool.shutdown();
		}
	}

	// ── 미리 만들기와 지우기 ─────────────────────────────────────────────────────────────────────────

	@Test
	void nextMonthIsReadyAndOnlyExpiredMonthsAreDropped() throws Exception {
		createTable();
		for (String month : List.of("2028-11", "2028-12", "2029-01", "2030-01")) {
			insert(month + "-15T00:00:00+09:00");
		}
		months("2030-01-31T23:59:00+09:00").maintain();

		assertThat(rowsPerTable()).containsEntry("link_speed_5m_202901", 1L).containsKey("link_speed_5m_203002")
				.doesNotContainKeys("link_speed_5m_202811", "link_speed_5m_202812");
		assertThat(registry.get("roadstream.history.ready.until").gauge().value()).isEqualTo(ms("2030-03-01T00:00:00+09:00") / 1000.0);
		assertThat(registry.get("roadstream.history.expired.months").gauge().value()).isZero();
	}

	@Test
	void wrongClockDoesNotEraseHistory() throws Exception {
		createTable();
		insert("2029-01-15T00:00:00+09:00");
		insert("2030-01-15T00:00:00+09:00");
		months("2040-01-15T00:00:00+09:00").maintain(); // 시계가 10년 앞으로 갔다

		assertThat(jdbc.queryForObject("SELECT count(*) FROM link_speed_5m", Integer.class)).isEqualTo(2);
	}

	@Test
	void droppingGivesUpQuicklyWhileSomeoneIsReadingAndSucceedsLater() throws Exception {
		createTable();
		insert("2028-12-15T00:00:00+09:00");
		insert("2030-01-15T00:00:00+09:00");
		HistoryMonths months = months("2030-01-15T00:00:00+09:00");
		try (Connection reader = jdbc.getDataSource().getConnection()) {
			reader.setAutoCommit(false);
			reader.createStatement().executeQuery("SELECT count(*) FROM link_speed_5m");
			long started = System.nanoTime();
			months.maintain();
			assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(3));
			assertThat(rowsPerTable()).containsKeys("link_speed_5m_202812", "link_speed_5m_203002"); // 만드는 일은 막히지 않는다
			assertThat(registry.get("roadstream.history.expired.months").gauge().value()).isEqualTo(1);
		}
		months.maintain();
		assertThat(rowsPerTable()).doesNotContainKey("link_speed_5m_202812");
		assertThat(registry.get("roadstream.history.expired.months").gauge().value()).isZero();
	}

	// ── 나누기 전의 표 옮기기 ────────────────────────────────────────────────────────────────────────

	@Test
	void oldTableIsMovedWithoutLosingARow() throws Exception {
		String before = oldTableWithThreeMonths();
		run(currentSql());

		assertThat(jdbc.queryForObject(CHECKSUM, String.class)).isEqualTo(before);
		assertThat(rowsPerTable()).containsKeys("link_speed_5m_202610", "link_speed_5m_202611", "link_speed_5m_202612");
		assertThat(jdbc.queryForObject("SELECT to_regclass('link_speed_5m_old') IS NULL", Boolean.class)).isTrue();
		assertThat(jdbc.queryForList("SELECT indexname FROM pg_indexes WHERE tablename = 'link_speed_5m'", String.class))
				.containsExactlyInAnyOrder("link_speed_5m_pkey", "link_speed_5m_window_idx");

		run(currentSql()); // up 할 때마다 다시 돌아간다
		assertThat(jdbc.queryForObject(CHECKSUM, String.class)).isEqualTo(before);
	}

	@Test
	void failedMoveLeavesTheOldTableAsItWas() throws Exception {
		String before = oldTableWithThreeMonths();
		String copied = "point_count, updated_at FROM link_speed_5m_old;";
		assertThat(currentSql()).containsOnlyOnce(copied);
		String losesOneRow = currentSql().replace(copied, copied + " DELETE FROM link_speed_5m WHERE link_id = 'L1' AND window_start = '2026-11-01 00:00+09';");

		assertThatThrownBy(() -> run(losesOneRow)).hasMessageContaining("옮긴 앞뒤가 다르다");
		assertThat(jdbc.queryForObject(CHECKSUM, String.class)).isEqualTo(before);
		assertThat(jdbc.queryForObject("SELECT relkind::text FROM pg_class WHERE oid = 'link_speed_5m'::regclass", String.class)).isEqualTo("r");
	}

	private String oldTableWithThreeMonths() throws Exception {
		run(OLD_TABLE);
		jdbc.execute("""
				INSERT INTO link_speed_5m SELECT 'L' || l, t, l * 3.1, l, l * 10, t + interval '6 min'
				FROM generate_series(1, 5) l, generate_series(timestamptz '2026-10-31 00:00+09', '2026-12-01 23:55+09', '5 min') t""");
		return jdbc.queryForObject(CHECKSUM, String.class);
	}

	// ── 도구 ──────────────────────────────────────────────────────────────────────────────────────

	private static String currentSql() throws Exception {
		return Files.readString(Path.of("../infra/db/link_speed.sql"));
	}

	/** 표를 만들고, 오늘 날짜로 생긴 달은 치운다. 테스트를 언제 돌려도 결과가 같게 하려는 것이다. */
	private void createTable() throws Exception {
		run(currentSql());
		rowsPerTable().keySet().forEach(table -> jdbc.execute("DROP TABLE " + table));
	}

	/** network-loader 와 같은 방법(psql)으로 돌린다. */
	private static void run(String sql) throws Exception {
		POSTGRES.copyFileToContainer(Transferable.of(sql), "/tmp/run.sql");
		ExecResult result = POSTGRES.execInContainer("psql", "-U", "postgres", "-v", "ON_ERROR_STOP=1", "-f", "/tmp/run.sql");
		if (result.getExitCode() != 0) {
			throw new IllegalStateException(result.getStderr());
		}
	}

	private HistoryMonths months(String now) {
		AggregatorProperties defaults = new Binder(new MapConfigurationPropertySource(Map.of()))
				.bindOrCreate("roadstream.aggregator", AggregatorProperties.class);
		assertThat(defaults.historyMonths()).isEqualTo(13);
		return new HistoryMonths(jdbc, Clock.fixed(Instant.ofEpochMilli(ms(now)), ZoneOffset.UTC), new HistoryMetrics(registry), defaults);
	}

	private SpeedHistoryStore store(String now) {
		return new SpeedHistoryStore(jdbc, months(now));
	}

	private void insert(String windowStart) {
		jdbc.queryForList("SELECT ensure_link_speed_month(?::timestamptz)", windowStart);
		jdbc.update("INSERT INTO link_speed_5m VALUES ('A', ?::timestamptz, 30, 1, 5)", windowStart);
	}

	private Map<String, Long> rowsPerTable() {
		Map<String, Long> rows = new TreeMap<>();
		for (String table : jdbc.queryForList("SELECT inhrelid::regclass::text FROM pg_inherits WHERE inhparent = 'link_speed_5m'::regclass", String.class)) {
			rows.put(table, jdbc.queryForObject("SELECT count(*) FROM " + table, Long.class));
		}
		return rows;
	}

	private static LinkSpeed speed(String linkId, String windowStart) {
		return new LinkSpeed(1, linkId, ms(windowStart), 30, 1, 5, ms(windowStart) + 360_000);
	}

	private static long ms(String time) {
		return OffsetDateTime.parse(time).toInstant().toEpochMilli();
	}
}
