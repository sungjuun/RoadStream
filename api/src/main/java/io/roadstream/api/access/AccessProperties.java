package io.roadstream.api.access;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 접근 제한 설정. 값은 application.yml 에 있다.
 *
 * @param anonymous  키 없이 부를 때, 접속 주소마다
 * @param keyed      키로 부를 때, 키마다
 * @param maxClients 기억하는 접속 주소의 수. 10만 개에 13MB 쯤 든다
 */
@ConfigurationProperties("roadstream.api.access")
record AccessProperties(Limit anonymous, Limit keyed, int maxClients) {
}
