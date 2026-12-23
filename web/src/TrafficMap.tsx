import { AttributionControl, Map as MapLibreMap, NavigationControl, Popup, setWorkerUrl, type LngLat, type StyleSpecification } from 'maplibre-gl';
import workerUrl from 'maplibre-gl/dist/maplibre-gl-worker.mjs?url';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { createPortal } from 'react-dom';

import type { LatestSpeeds, Links } from './api.ts';
import { FEW_VEHICLES } from './levels.ts';
import { boundsOf } from './links.ts';
import { buildStyle, HIT_AREA, LINKS, PLATE_BLUE, SELECTED_LAYERS } from './mapStyle.ts';

setWorkerUrl(workerUrl);

export interface Selection {
  linkId: string;
  at: LngLat;
}

interface Props {
  links: Links;
  basemap: StyleSpecification;
  speeds: LatestSpeeds | undefined;
  selection: Selection | undefined;
  onSelect: (selection: Selection | undefined) => void;
  /** 고른 도로 위에 띄울 내용. */
  children: ReactNode;
}

export function TrafficMap({ links, basemap, speeds, selection, onSelect, children }: Props) {
  const container = useRef<HTMLDivElement>(null);
  const [map, setMap] = useState<MapLibreMap>();
  const [popupContent] = useState(() => document.createElement('div'));

  useEffect(() => {
    const wide = window.innerWidth > 720; // 안내판이 넓은 화면에서는 왼쪽, 좁은 화면에서는 아래에 있다 (styles.css)
    const map = new MapLibreMap({
      container: container.current!,
      style: buildStyle(basemap, links),
      bounds: boundsOf(links),
      // 처음 화면에서 안내판이 도로를 가리지 않게 그만큼 비운다
      fitBoundsOptions: { padding: wide ? { left: 340, top: 24, right: 24, bottom: 32 } : { left: 12, top: 12, right: 12, bottom: 270 } },
      minZoom: 10,
      dragRotate: false,
      touchPitch: false,
      attributionControl: false,
      locale: {
        'Map.Title': '소통 상황 지도',
        'NavigationControl.ZoomIn': '확대',
        'NavigationControl.ZoomOut': '축소',
        'AttributionControl.ToggleAttribution': '지도 데이터 출처',
      },
    });
    map.touchZoomRotate.disableRotation();
    map.keyboard.disableRotation();
    map.addControl(new NavigationControl({ showCompass: false }), 'top-right');
    map.addControl(new AttributionControl(), wide ? 'bottom-right' : 'top-left'); // 지도 데이터의 이용 조건이라 항상 보여야 한다
    map.once('style.load', () => {
      map.addImage('direction', directionIcon(), { pixelRatio: 2 });
      setMap(map);
    });
    map.on('click', (event) => {
      const link = map.queryRenderedFeatures(event.point, { layers: [HIT_AREA] })[0];
      onSelect(link && { linkId: String(link.id), at: event.lngLat });
    });
    map.on('mouseenter', HIT_AREA, () => (map.getCanvas().style.cursor = 'pointer'));
    map.on('mouseleave', HIT_AREA, () => (map.getCanvas().style.cursor = ''));
    return () => {
      setMap(undefined);
      map.remove();
    };
  }, [links, basemap, onSelect]);

  useEffect(() => {
    if (!map || !speeds) {
      return;
    }
    map.removeFeatureState({ source: LINKS }); // 이번 구간에 값이 없는 링크는 "정보 없음"으로 돌아간다
    for (const { link_id, level, vehicle_count } of speeds.links) {
      map.setFeatureState({ source: LINKS, id: link_id }, { level, faint: vehicle_count < FEW_VEHICLES });
    }
  }, [map, speeds]);

  useEffect(() => {
    if (!map || !selection) {
      return;
    }
    const setSelected = (linkId: string) =>
      SELECTED_LAYERS.forEach((layer) => map.setFilter(layer, ['==', ['get', 'link_id'], linkId]));
    setSelected(selection.linkId);
    const popup = new Popup({ closeButton: false, closeOnClick: false, maxWidth: 'none', offset: 14 })
      .setLngLat(selection.at)
      .setDOMContent(popupContent)
      .addTo(map);
    return () => {
      popup.remove();
      if (map.getLayer(SELECTED_LAYERS[0]!)) { // 지도가 먼저 지워졌으면 할 일이 없다
        setSelected('');
      }
    };
  }, [map, selection, popupContent]);

  return (
    <>
      <div ref={container} className="map" />
      {createPortal(children, popupContent)}
    </>
  );
}

/** 고른 도로의 진행 방향을 가리키는 화살촉. */
function directionIcon(): ImageData {
  const size = 44;
  const canvas = document.createElement('canvas');
  canvas.width = canvas.height = size;
  const draw = canvas.getContext('2d')!;
  draw.beginPath();
  draw.moveTo(10, 7);
  draw.lineTo(38, 22);
  draw.lineTo(10, 37);
  draw.lineTo(17, 22);
  draw.closePath();
  draw.lineJoin = 'round';
  draw.lineWidth = 6;
  draw.strokeStyle = '#fff';
  draw.stroke();
  draw.fillStyle = PLATE_BLUE;
  draw.fill();
  return draw.getImageData(0, 0, size, size);
}
