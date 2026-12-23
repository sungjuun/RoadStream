package io.roadstream.api.error;

/** 지금 도로망에 없는 링크. */
public class LinkNotFoundException extends RuntimeException {

	public LinkNotFoundException(String linkId) {
		super("링크 " + linkId + " 가 없다. /api/v1/links 의 link_id 를 쓴다");
	}
}
