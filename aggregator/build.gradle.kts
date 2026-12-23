plugins {
	java
	id("org.springframework.boot") version "4.2.0"
	id("io.spring.dependency-management") version "1.1.7"
}

group = "io.roadstream"
version = "0.0.1-SNAPSHOT"
description = "RoadStream 5-minute link speed aggregator"

java {
	toolchain {
		languageVersion = JavaLanguageVersion.of(17)
	}
}

repositories {
	mavenCentral()
}

// 정확도 평가 도구. 정답 데이터가 있어야 돌릴 수 있는 개발용 코드라서 배포하는 jar 에 넣지 않으려고 소스를 나눈다.
val evalSources: SourceSet = sourceSets.create("eval") {
	compileClasspath += sourceSets.main.get().output
	runtimeClasspath += sourceSets.main.get().output
}
configurations["evalImplementation"].extendsFrom(configurations.implementation.get())
configurations["evalRuntimeOnly"].extendsFrom(configurations.runtimeOnly.get())

dependencies {
	implementation("tools.jackson.core:jackson-databind")
	testImplementation(evalSources.output)
	testImplementation("org.springframework.boot:spring-boot-starter-test")
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test> {
	useJUnitPlatform()
}

tasks.withType<JavaCompile> {
	options.encoding = "UTF-8"
}

// 정답과 대조해 대표속도의 오차 표를 출력한다: ./gradlew evaluate  (다른 데이터로 재려면 -Pdata=<폴더>)
// 데이터 폴더에 matched.jsonl 이 있어야 한다. matcher/ 의 ./gradlew exportMatched 로 만든다
tasks.register<JavaExec>("evaluate") {
	group = "verification"
	description = "시뮬레이터의 정답 데이터로 링크별 5분 대표속도의 정확도를 잰다"
	classpath = evalSources.runtimeClasspath
	mainClass = "io.roadstream.aggregator.eval.EvaluateMain"
	args("../simulator/data/network/links.geojson", (findProperty("data") ?: "../simulator/data/output").toString())
	findProperty("vehicles")?.let { args(it.toString()) } // 일부 차량의 점만 쓴다: -Pvehicles=100
	jvmArgs("-Dstdout.encoding=UTF-8", "-Dfile.encoding=UTF-8")
}
