package io.roadstream.api.link;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@Tag(name = "교통정보")
class LinkController {

	private final LinkCatalog links;

	LinkController(LinkCatalog links) {
		this.links = links;
	}

	@GetMapping(path = "/api/v1/links", produces = "application/geo+json")
	@Operation(summary = "도로 링크의 모양과 이름", description = "GeoJSON. 거의 바뀌지 않으므로 처음에 한 번만 받고, 속도는 따로 받아 link_id 로 잇는다.")
	@ApiResponse(responseCode = "200", description = "모든 링크")
	@ApiResponse(responseCode = "304", description = "전에 받은 것(If-None-Match)과 같다")
	ResponseEntity<byte[]> links() {
		return ResponseEntity.ok()
				.cacheControl(CacheControl.noCache()) // 저장해 두되, 쓰기 전에 바뀌었는지 물어보라는 뜻
				.eTag(links.etag())
				.body(links.geoJson());
	}
}
