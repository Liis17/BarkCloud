import React from 'react';
import { Icon } from '../Icon';
import { MediaThumb } from './MediaThumb';
import { VideoBadge } from './VideoBadge';
import { GRID_SIZES } from '../../lib/format';
import type { MediaItem } from '../../lib/types';

/** Квадратная плитка медиа сетки `.photo-grid` (страницы «Фото» и «Видео»). */
export function PhotoTile({ m, selecting, checked, onToggle, onOpen, onMenu }: {
  m: MediaItem;
  selecting: boolean;
  checked: boolean;
  onToggle: (shift: boolean) => void;
  onOpen: (m: MediaItem) => void;
  onMenu: (e: React.MouseEvent, m: MediaItem) => void;
}) {
  return (
    <div
      className={'photo' + (checked ? ' checked' : '')}
      data-media-id={m.id}
      onClick={(e) => (e.shiftKey ? onToggle(true) : selecting ? onToggle(false) : onOpen(m))}
      onContextMenu={(e) => onMenu(e, m)}
    >
      <MediaThumb media={m} sizes={GRID_SIZES} colorPlaceholder />
      <button className="selbox" onClick={(e) => { e.stopPropagation(); onToggle(e.shiftKey); }} title="Выбрать">
        {checked ? <Icon.check size={14} /> : null}
      </button>
      {m.kind === 'video' && <VideoBadge media={m} />}
    </div>
  );
}
