import type { StyleSpecification } from 'maplibre-gl';

const OPEN_FREE_MAP = 'https://tiles.openfreemap.org/styles/positron';

/** 배경지도를 받지 못했을 때 쓰는 빈 바탕. 소통 상황은 배경지도 없이도 보여야 한다. */
const BLANK: StyleSpecification = {
  version: 8,
  sources: {},
  layers: [{ id: 'background', type: 'background', paint: { 'background-color': '#f2f3f0' } }],
};

/** 배경지도(OpenFreeMap). 도로 색이 잘 보이도록 색이 옅은 스타일을 쓴다. */
export async function getBasemap(): Promise<StyleSpecification> {
  try {
    const response = await fetch(OPEN_FREE_MAP, { signal: AbortSignal.timeout(3_000) });
    return response.ok ? adjustLabels(await response.json()) : BLANK;
  } catch {
    return BLANK;
  }
}

/** 소통 색이 주인공이 되도록 배경지도의 글자를 다듬는다. */
function adjustLabels(style: StyleSpecification): StyleSpecification {
  // 노선 번호 표지는 도로를 가리므로 뺀다
  style.layers = style.layers.filter((layer) => !layer.id.includes('shield'));
  for (const layer of style.layers) {
    if (layer.type !== 'symbol') {
      continue;
    }
    // 이름이 영문과 한글로 함께 적혀 있어 한글만 남긴다
    if (JSON.stringify(layer.layout?.['text-field'] ?? '').includes('"name')) {
      layer.layout = { ...layer.layout, 'text-field': ['coalesce', ['get', 'name:ko'], ['get', 'name']] };
    }
    // 도로 이름은 색칠한 선 위에 놓이므로 진하게 쓰고 흰 테두리를 두른다
    if (layer.id.startsWith('highway-name')) {
      layer.paint = { ...layer.paint, 'text-color': '#1b2126', 'text-halo-color': '#fff', 'text-halo-width': 2 };
    }
  }
  return style;
}
