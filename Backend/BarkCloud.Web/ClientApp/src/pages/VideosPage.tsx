import React from 'react';
import { useLocation, useNavigate } from 'react-router-dom';
import { Icon } from '../components/Icon';
import { MediaThumb } from '../components/media/MediaThumb';
import { PhotoTile } from '../components/media/PhotoTile';
import { Lightbox } from '../components/media/Lightbox';
import { EmptyState, Loading } from '../components/ui/EmptyState';
import { FileDropOverlay } from '../components/ui/FileDropOverlay';
import { SortControl } from '../components/ui/SortControl';
import { MediaSearchResults } from '../components/search/MediaSearchResults';
import { useToast } from '../hooks/useToast';
import { useInfiniteMedia } from '../hooks/useInfiniteMedia';
import { resetMediaGalleryScroll, useMediaGalleryScroll } from '../hooks/useMediaGalleryScroll';
import { useMediaStats } from '../hooks/useMediaStats';
import { useMediaActions } from '../hooks/useMediaActions';
import { useFileDrop } from '../hooks/useFileDrop';
import { useBulkMedia } from '../hooks/useBulkMedia';
import { usePageHeader } from '../hooks/usePageHeader';
import { useUploadActions } from '../hooks/useUploadManager';
import { apiGet, pickFiles } from '../lib/api';
import { plural, dateLabel, groupByDate, mediaDay } from '../lib/format';
import { searchHitToCardFile, type SearchHit } from '../lib/search';
import { DEFAULT_SORT, MEDIA_SORTS, parseSort, VIDEO_SORT_KEY, sortChoice } from '../lib/sort';
import { useStoredChoice, VIDEO_LAYOUT_KEY, VIDEO_LAYOUTS } from '../lib/viewPrefs';
import type { Album, MediaItem, VideoMeta } from '../lib/types';

let lastVideoAttachVersion: number | null = null;

function fmtSize(bytes: number): string {
  if (!bytes) return '0 Б';
  const u = ['Б', 'КБ', 'МБ', 'ГБ', 'ТБ'];
  let i = 0,
    v = bytes;
  while (v >= 1024 && i < u.length - 1) {
    v /= 1024;
    i++;
  }
  return (i === 0 ? v.toFixed(0) : v.toFixed(v < 10 ? 1 : 0)).replace('.', ',') + ' ' + u[i];
}
function resLabel(m: MediaItem): string {
  // По меньшей стороне — корректно для вертикальных (портретных) роликов.
  const w = m.width || 0;
  const h = m.height || 0;
  const lines = w && h ? Math.min(w, h) : h;
  if (lines >= 2160) return '4K';
  if (lines >= 1440) return '2K';
  if (lines >= 1080) return '1080p';
  if (lines >= 720) return '720p';
  if (lines > 0) return 'SD';
  return '';
}
function shortDate(m: MediaItem, byTaken: boolean): string {
  const day = mediaDay(m, byTaken);
  return day ? dateLabel(day) : '';
}
function fmtDuration(seconds: number): string {
  const s = Math.round(seconds);
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const sec = s % 60;
  const pad = (n: number) => (n < 10 ? '0' + n : String(n));
  return h > 0 ? `${h}:${pad(m)}:${pad(sec)}` : `${m}:${pad(sec)}`;
}
const CODEC_NAMES: Record<string, string> = {
  hevc: 'H.265', h265: 'H.265', h264: 'H.264', avc: 'H.264', av1: 'AV1',
  vp9: 'VP9', vp8: 'VP8', mpeg4: 'MPEG-4', mpeg2video: 'MPEG-2', prores: 'ProRes',
  aac: 'AAC', mp3: 'MP3', opus: 'Opus', flac: 'FLAC', vorbis: 'Vorbis',
  ac3: 'AC-3', eac3: 'E-AC-3', alac: 'ALAC', pcm_s16le: 'PCM', pcm_s24le: 'PCM',
};
function prettyCodec(c?: string): string {
  if (!c) return '';
  const k = c.toLowerCase();
  return CODEC_NAMES[k] || c.toUpperCase();
}
/** «H.265 | AAC» — кодеки видео и аудио через вертикальную черту. */
function codecLabel(v?: VideoMeta): string {
  if (!v) return '';
  return [prettyCodec(v.videoCodec), prettyCodec(v.audioCodec)].filter(Boolean).join(' | ');
}
const HIGH_BITRATE = 100_000_000; // 100 Мбит/с
function fmtMbps(bps: number): string {
  return Math.round(bps / 1_000_000) + ' Мбит/с';
}

function VideoCard({ m, byTaken, selecting, checked, onToggle, onOpen, onMenu }: {
  m: MediaItem;
  byTaken: boolean;
  selecting: boolean;
  checked: boolean;
  onToggle: (shift: boolean) => void;
  onOpen: (m: MediaItem) => void;
  onMenu: (e: React.MouseEvent, m: MediaItem) => void;
}) {
  const res = resLabel(m);
  const v = m.video;
  const dur = v?.duration ? fmtDuration(v.duration) : '';
  const codecs = codecLabel(v);
  const hdr = v?.hdr === true;
  const highBitrate = (v?.bitrate || 0) > HIGH_BITRATE;
  return (
    <div
      className={'vcard' + (checked ? ' checked' : '')}
      data-media-id={m.id}
      onClick={(e) => (e.shiftKey ? onToggle(true) : selecting ? onToggle(false) : onOpen(m))}
      onContextMenu={(e) => onMenu(e, m)}
    >
      <div className="vthumb">
        <MediaThumb media={m} sizes="(max-width: 700px) 100vw, 320px" colorPlaceholder />
        <button className="selbox" onClick={(e) => { e.stopPropagation(); onToggle(e.shiftKey); }} title="Выбрать">
          {checked ? <Icon.check size={14} /> : null}
        </button>
        <button className="play">
          <Icon.play size={22} />
        </button>

        {/* верх-право: разрешение, HDR, кодеки — отдельными плашками */}
        {(res || hdr || codecs) && (
          <div className="v-badges tr">
            {res && <span className="vbadge res">{res}</span>}
            {hdr && <span className="vbadge hdr">HDR</span>}
            {codecs && <span className="vbadge codec">{codecs}</span>}
          </div>
        )}

        {/* низ-лево: высокий битрейт (> 100 Мбит/с) */}
        {highBitrate && (
          <div className="vbadge bitrate" title="Суммарный битрейт выше 100 Мбит/с">
            <Icon.arrow size={12} style={{ transform: 'rotate(-90deg)' }} />
            {fmtMbps(v!.bitrate!)}
          </div>
        )}

        {/* низ-право: длительность */}
        {dur && <div className="vbadge dur">{dur}</div>}
      </div>
      <div className="vt">{m.name}</div>
      <div className="vmeta">
        <span>{shortDate(m, byTaken)}</span>
        <span className="dot">·</span>
        <span>{m.sizeLabel || fmtSize(m.size)}</span>
      </div>
    </div>
  );
}

export function VideosPage() {
  const location = useLocation();
  const navigate = useNavigate();
  const searchQuery = (new URLSearchParams(location.search).get('q') || '').trim();
  const openFileId = new URLSearchParams(location.search).get('open') || '';
  const [albums, setAlbums] = React.useState<Album[] | null>(null);
  const [lightbox, setLightbox] = React.useState<number | null>(null);
  const [deepMedia, setDeepMedia] = React.useState<MediaItem | null>(null);
  const resolvedOpenId = React.useRef('');
  // Переключатель на странице; то же значение доступно в Настройки → Внешний вид.
  const [layout, setLayout] = useStoredChoice(VIDEO_LAYOUT_KEY, VIDEO_LAYOUTS, 'cards');
  const [toastNode, toast] = useToast();
  const { enqueue, attachVersion } = useUploadActions();

  const [sortValue, setSortValue] = useStoredChoice(VIDEO_SORT_KEY, MEDIA_SORTS, DEFAULT_SORT);
  const sort = parseSort(sortValue);
  const byTaken = sort.field === 'taken';
  const { items: videos, loading, hasLoadedPage, error, retry, sentinelRef, removeItem, updateItem, refreshHead } = useInfiniteMedia('video', sortValue);
  const { stats: mediaStats, refresh: refreshMediaStats } = useMediaStats('video', attachVersion, toast);
  const preserveVisibleItem = useMediaGalleryScroll('video', !searchQuery && !openFileId, videos);
  const attachVersionRef = React.useRef(attachVersion);
  const galleryActiveRef = React.useRef(!searchQuery && !openFileId);
  attachVersionRef.current = attachVersion;
  galleryActiveRef.current = !searchQuery && !openFileId;

  React.useEffect(() => {
    if (!openFileId || resolvedOpenId.current === openFileId) return;
    const index = videos.findIndex((item) => item.id === openFileId);
    if (index >= 0) {
      resolvedOpenId.current = openFileId;
      setLightbox(index);
      return;
    }
    resolvedOpenId.current = openFileId;
    apiGet<SearchHit>(`/api/search/hit?kind=video&id=${encodeURIComponent(openFileId)}`)
      .then((hit) => setDeepMedia({ ...searchHitToCardFile(hit), entriesCount: 0, entryNames: [], entryIds: [] }))
      .catch((e) => { toast((e as Error).message || 'Видео больше недоступно', 'err'); navigate('/videos', { replace: true }); });
  }, [openFileId, videos, toast, navigate]);

  const loadAlbums = React.useCallback(() => {
    apiGet<{ albums: Album[] }>('/api/albums')
      .then((d) => setAlbums(d.albums || []))
      .catch((e) => {
        toast((e as Error).message, 'err');
        setAlbums([]);
      });
  }, [toast]);

  React.useEffect(() => {
    loadAlbums();
  }, [loadAlbums]);

  const actionsCtx = useMediaActions({
    albums: albums || [],
    toast,
    onRenamed: (m, name) => updateItem(m.id, { entryNames: [name, ...(m.entryNames || []).slice(1)] }),
    onRemoved: (m) => {
      removeItem(m.id);
      void refreshMediaStats();
    },
    onItemPatched: updateItem,
    reloadAlbums: loadAlbums,
  });

  async function doUpload(dropped?: File[]) {
    const files = dropped && dropped.length ? dropped : await pickFiles({ accept: 'video/*' });
    if (!files.length) return;
    enqueue(files, { routeByMediaKind: true });
  }

  const { over, dropHandlers } = useFileDrop((f) => doUpload(f));
  const bulk = useBulkMedia({
    items: videos,
    albums: albums || [],
    toast,
    onRemoved: removeItem,
    onRemovedBatch: () => { void refreshMediaStats(); },
    onReloadAlbums: loadAlbums,
  });

  // «Последнее» верно только для порядка от новых к старым.
  const featured = sort.desc && videos.length ? videos[0] : null;
  const groups = React.useMemo(() => groupByDate(videos, byTaken), [videos, byTaken]);

  React.useEffect(() => {
    if (lastVideoAttachVersion === null) {
      lastVideoAttachVersion = attachVersion;
      return;
    }
    if (lastVideoAttachVersion === attachVersion || searchQuery || openFileId) return;
    const refreshVersion = attachVersion;
    const isCurrent = () => attachVersionRef.current === refreshVersion && galleryActiveRef.current;
    void refreshHead(preserveVisibleItem, isCurrent).then((applied) => {
      if (applied && isCurrent()) lastVideoAttachVersion = refreshVersion;
    });
  }, [attachVersion, searchQuery, openFileId, refreshHead, preserveVisibleItem]);
  const stats = [
    { k: 'Всего видео', v: mediaStats ? String(mediaStats.totalCount) : '—' },
    { k: 'Занято видео', v: mediaStats ? fmtSize(mediaStats.totalSizeBytes) : '—' },
    { k: 'Альбомов', v: albums ? String(albums.length) : '—' },
  ];

  usePageHeader(
    () => ({
      title: 'Видео',
      documentTitle: 'Видео',
      kicker: (
        <>
          <span>Библиотека</span>
          <span className="sep">/</span>
          <span className="cur">Видео</span>
        </>
      ),
      actions: (
        <button className="btn primary" onClick={() => doUpload()}>
          <Icon.upload size={16} /> Загрузить видео
        </button>
      ),
    }),
    [],
  );

  if (searchQuery) {
    return (
      <>
        {toastNode}
        <MediaSearchResults q={searchQuery} albums={albums || []} toast={toast} reloadAlbums={loadAlbums} />
      </>
    );
  }

  return (
    <>
      {toastNode}
      {actionsCtx.overlay}
      {bulk.bar}
      {bulk.overlay}

      <div className={'dropzone' + (over ? ' drop-over' : '')} {...dropHandlers}>
        {over && <FileDropOverlay detail="Файлы будут распределены по стандартным папкам по формату" />}

      <div className="stat-strip">
        {stats.map((s, i) => (
          <div key={i} className="stat">
            <div className="k">{s.k}</div>
            <div className="v">{s.v}</div>
          </div>
        ))}
      </div>

      <div className="vid-toolbar">
        <div className="chip-row">
          <span className="chip active">
            <Icon.check size={16} /> Все видео
            <span className="count">{mediaStats ? mediaStats.totalCount : '—'}</span>
          </span>
        </div>
        <div className="right">
          <SortControl
            value={sort}
            fields={['uploaded', 'taken']}
            onChange={(next) => { resetMediaGalleryScroll('video'); setSortValue(sortChoice(next)); }}
          />
          <button className={'icon-btn' + (layout === 'cards' ? ' active' : '')} title="Карточками" aria-pressed={layout === 'cards'} onClick={() => setLayout('cards')}>
            <Icon.list size={18} />
          </button>
          <button className={'icon-btn' + (layout === 'grid' ? ' active' : '')} title="Сеткой как в «Фото»" aria-pressed={layout === 'grid'} onClick={() => setLayout('grid')}>
            <Icon.grid size={18} />
          </button>
        </div>
      </div>

      {(error && !hasLoadedPage ? (
          <div className="sys-banner err" role="alert">
            {error.message}
            <button className="btn text" onClick={retry}>Повторить</button>
          </div>
        ) : loading && videos.length === 0 ? (
          <Loading />
        ) : error && videos.length === 0 ? (
          <div className="sys-banner err" role="alert">
            {error.message}
            <button className="btn text" onClick={retry}>Повторить</button>
          </div>
        ) : videos.length === 0 ? (
          <EmptyState
            icon="video"
            title="Пока нет видео"
            hint="Загрузите ролики — обложкой станет кадр из видео."
            action={
              <button className="btn primary" onClick={() => doUpload()}>
                <Icon.upload size={16} /> Загрузить видео
              </button>
            }
          />
        ) : (
          <>
            {featured && (
              <div className="featured-vid" onClick={() => setLightbox(0)} onContextMenu={(e) => actionsCtx.openMenu(e, featured)}>
                <MediaThumb media={featured} sizes="100vw" colorPlaceholder />
                <div className="overlay">
                  <div className="kicker">
                    <span className="pin">★ Последнее</span>
                    <span>{shortDate(featured, byTaken)}</span>
                  </div>
                  <div className="title">{featured.name}</div>
                  <div className="meta-row">
                    {resLabel(featured) && (
                      <span>
                        <span className="key">Качество</span> {resLabel(featured)}
                      </span>
                    )}
                    <span>
                      <span className="key">Размер</span> {featured.sizeLabel || fmtSize(featured.size)}
                    </span>
                    {featured.width > 0 && (
                      <span>
                        <span className="key">Кадр</span> {featured.width}×{featured.height}
                      </span>
                    )}
                  </div>
                </div>
                <button className="play-btn">
                  <Icon.play size={36} />
                </button>
                {resLabel(featured) && <div className="res-badge">{resLabel(featured)}</div>}
              </div>
            )}

            {groups.map((g) => (
              <div key={g.key} className="date-group">
                <div className="date-head">
                  <h3>{g.label}</h3>
                  <div className="right">
                    <span>
                      {g.items.length} {plural(g.items.length, 'ролик', 'ролика', 'роликов')}
                    </span>
                  </div>
                </div>
                <div className={layout === 'grid' ? 'photo-grid' : 'vid-grid'}>
                  {g.items.map((m) => {
                    const props = {
                      m,
                      selecting: bulk.active,
                      checked: bulk.isSelected(m.id),
                      onToggle: (shift: boolean) => bulk.toggle(m.id, shift),
                      onOpen: (mm: MediaItem) => { bulk.setAnchor(mm.id); setLightbox(videos.findIndex((v) => v.id === mm.id)); },
                      onMenu: (e: React.MouseEvent, mm: MediaItem) => { if (!bulk.openMenu(e, mm.id)) actionsCtx.openMenu(e, mm); },
                    };
                    return layout === 'grid'
                      ? <PhotoTile key={m.id} {...props} />
                      : <VideoCard key={m.id} byTaken={byTaken} {...props} />;
                  })}
                </div>
              </div>
            ))}
            {error && <div className="sys-banner err" role="alert">{error.message}<button className="btn text" onClick={retry}>Повторить</button></div>}
            <div ref={sentinelRef} className="infinite-sentinel">
              {loading && videos.length > 0 && <Loading label="Загрузка…" />}
            </div>
          </>
        ))}
      </div>

      {lightbox !== null && <Lightbox items={videos} index={lightbox} actions={actionsCtx.api} onClose={() => setLightbox(null)} />}
      {deepMedia && <Lightbox media={deepMedia} actions={actionsCtx.api} onClose={() => { setDeepMedia(null); navigate('/videos', { replace: true }); }} />}
    </>
  );
}
