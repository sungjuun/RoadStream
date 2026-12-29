import type { StyleSpecification } from 'maplibre-gl';
import { useCallback, useEffect, useState } from 'react';

import { getLatestSpeeds, getLinks, TooManyRequests, type LatestSpeeds, type Links } from './api.ts';
import { getBasemap } from './basemap.ts';
import { bearing } from './links.ts';
import type { Failure } from './notice.ts';
import { Panel } from './Panel.tsx';
import { RoadSign } from './RoadSign.tsx';
import { TrafficMap, type Selection } from './TrafficMap.tsx';

const REFRESH_MS = 30_000;

export function App() {
  const [basemap, setBasemap] = useState<StyleSpecification>();
  const [links, setLinks] = useState<Links>();
  const [speeds, setSpeeds] = useState<LatestSpeeds>();
  const [failure, setFailure] = useState<Failure>();
  const [selection, setSelection] = useState<Selection>();
  const close = useCallback(() => setSelection(undefined), []);

  useEffect(() => {
    getBasemap().then(setBasemap);
  }, []);

  useEffect(() => {
    let haveLinks = false;
    async function refresh() {
      try {
        if (!haveLinks) { // 도로 모양은 한 번만 받는다. 처음에 실패했으면 다음 차례에 다시 받는다
          setLinks(await getLinks());
          haveLinks = true;
        }
        setSpeeds(await getLatestSpeeds());
        setFailure(undefined);
      } catch (error) {
        setFailure(error instanceof TooManyRequests ? 'busy' : 'offline'); // 전에 받은 색은 그대로 두고, 기준 시각과 함께 알린다
      }
    }
    refresh();
    const timer = setInterval(refresh, REFRESH_MS);
    return () => clearInterval(timer);
  }, []);

  const road = links?.features.find((link) => link.properties.link_id === selection?.linkId);
  return (
    <main>
      {links && basemap && (
        <TrafficMap links={links} basemap={basemap} speeds={speeds} selection={selection} onSelect={setSelection}>
          {road && (
            <RoadSign
              road={road.properties}
              bearing={bearing(road.geometry)}
              speed={speeds?.links.find((speed) => speed.link_id === road.properties.link_id)}
              onClose={close}
            />
          )}
        </TrafficMap>
      )}
      <Panel linkCount={links?.features.length ?? 0} speeds={speeds} failure={failure} />
    </main>
  );
}
