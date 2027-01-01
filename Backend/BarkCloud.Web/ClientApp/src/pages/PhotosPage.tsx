import React from 'react';
import { useLocation, useNavigate } from 'react-router-dom';
import { Icon } from '../components/Icon';
import { PhotoTile } from '../components/media/PhotoTile';
import { Lightbox } from '../components/media/Lightbox';
import { EmptyState, Loading } from '../components/ui/EmptyState';
import { FileDropOverlay } from '../components/ui/FileDropOverlay';
import { SortControl } from '../components/ui/SortControl';
import { MemoriesStrip } from '../components/memories/MemoriesStrip';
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
import { plural, groupByDate } from '../lib/format';
import { searchHitToCardFile, type SearchHit } from '../lib/search';
import { DEFAULT_SORT, MEDIA_SORTS, parseSort, PHOTO_SORT_KEY, sortChoice } from '../lib/sort';
import { useStoredChoice } from '../lib/viewPrefs';
import type { Album, MediaItem } from '../lib/types';

let lastPhotoAttachVersion: number | null = null;

export function PhotosPage() {
  const location = useLocation();
  const navigate = useNavigate();
  const searchQuery = (new URLSearchParams(location.search).get('q') || '').trim();
  const openFileId = new URLSearchParams(location.search).get('open') || '';
  const [albums, setAlbums] = React.useState<Album[] | null>(null);
  const [lightbox, setLightbox] = React.useState<number | null>(null);
  const [deepMedia, setDeepMedia] = React.useState<MediaItem | null>(null);
  const resolvedOpenId = React.useRef('');
  // Инкремент при удалении фото — «В этот день» перезагружается, иначе там остаётся удалённый снимок.
  const [memKey, setMemKey] = React.useState(0);
  const [toastNode, toast] = useToast();
  const { enqueue, attachVersion } = useUploadActions();

  const [sortValue, setSortValue] = useStoredChoice(PHOTO_SORT_KEY, MEDIA_SORTS, DEFAULT_SORT);
  const sort = parseSort(sortValue);
  const byTaken = sort.field === 'taken';
  const { items: photos, loading, hasLoadedPage, error, retry, sentinelRef, removeItem, updateItem, refreshHead } = useInfiniteMedia('photo', sortValue);
  const { stats: mediaStats, refresh: refreshMediaStats } = useMediaStats('photo', attachVersion, toast);
  const preserveVisibleItem = useMediaGalleryScroll('photo', !searchQuery && !openFileId, photos);
  const attachVersionRef = React.useRef(attachVersion);
  const galleryActiveRef = React.useRef(!searchQuery && !openFileId);
  attachVersionRef.current = attachVersion;
  galleryActiveRef.current = !searchQuery && !openFileId;

  React.useEffect(() => {
    if (!openFileId || resolvedOpenId.current === openFileId) return;
    const index = photos.findIndex((item) => item.id === openFileId);
    if (index >= 0) {
      resolvedOpenId.current = openFileId;
      setLightbox(index);
      return;
    }
    resolvedOpenId.current = openFileId;
    apiGet<SearchHit>(`/api/search/hit?kind=photo&id=${encodeURIComponent(openFileId)}`)
      .then((hit) => setDeepMedia({ ...searchHitToCardFile(hit), entriesCount: 0, entryNames: [], entryIds: [] }))
      .catch((e) => { toast((e as Error).message || 'Фото больше недоступно', 'err'); navigate('/photos', { replace: true }); });
  }, [openFileId, photos, toast, navigate]);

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
      setMemKey((k) => k + 1);
      void refreshMediaStats();
    },
    onItemPatched: updateItem,
    reloadAlbums: loadAlbums,
  });

  async function doUpload(dropped?: File[]) {
    const files = dropped && dropped.length ? dropped : await pickFiles({ accept: 'image/*' });
    if (!files.length) return;
    enqueue(files, { routeByMediaKind: true });
  }

  const { over, dropHandlers } = useFileDrop((f) => doUpload(f));
  const bulk = useBulkMedia({
    items: photos,
    albums: albums || [],
    toast,
    onRemoved: (id) => {
      removeItem(id);
      setMemKey((k) => k + 1);
    },
    onRemovedBatch: () => { void refreshMediaStats(); },
    onReloadAlbums: loadAlbums,
  });

  const groups = React.useMemo(() => groupByDate(photos, byTaken), [photos, byTaken]);

  React.useEffect(() => {
    if (lastPhotoAttachVersion === null) {
      lastPhotoAttachVersion = attachVersion;
      return;
    }
    if (lastPhotoAttachVersion === attachVersion || searchQuery || openFileId) return;
    const refreshVersion = attachVersion;
    const isCurrent = () => attachVersionRef.current === refreshVersion && galleryActiveRef.current;
    void refreshHead(preserveVisibleItem, isCurrent).then((applied) => {
      if (applied && isCurrent()) lastPhotoAttachVersion = refreshVersion;
    });
  }, [attachVersion, searchQuery, openFileId, refreshHead, preserveVisibleItem]);

  usePageHeader(
    () => ({
      title: 'Фотогалерея',
      documentTitle: 'Фото',
      kicker: (
        <>
          <span>Библиотека</span>
          <span className="sep">/</span>
          <span className="cur">Фото</span>
        </>
      ),
      actions: (
        <button className="btn primary" onClick={() => doUpload()}>
          <Icon.upload size={16} /> Загрузить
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

      <div className="photos-toolbar">
        <div className="chip-row">
          <span className="chip active">
            <Icon.check size={16} /> Все фото
            <span className="count">
              {mediaStats ? mediaStats.totalCount : '—'}
            </span>
          </span>
        </div>
        <div className="right">
          <SortControl
            value={sort}
            fields={['uploaded', 'taken']}
            onChange={(next) => { resetMediaGalleryScroll('photo'); setSortValue(sortChoice(next)); }}
          />
        </div>
      </div>

      <MemoriesStrip refreshKey={memKey} actions={actionsCtx.api} />

      {(error && !hasLoadedPage ? (
          <div className="sys-banner err" role="alert">
            {error.message}
            <button className="btn text" onClick={retry}>Повторить</button>
          </div>
        ) : loading && photos.length === 0 ? (
          <Loading />
        ) : error && photos.length === 0 ? (
          <div className="sys-banner err" role="alert">
            {error.message}
            <button className="btn text" onClick={retry}>Повторить</button>
          </div>
        ) : photos.length === 0 ? (
          <EmptyState
            icon="photo"
            title="Пока нет фотографий"
            hint="Загрузите снимки — они появятся здесь и в галерее."
            action={
              <button className="btn primary" onClick={() => doUpload()}>
                <Icon.upload size={16} /> Загрузить
              </button>
            }
          />
        ) : (
          <>
            {groups.map((g) => (
              <div key={g.key} className="date-group">
                <div className="date-head">
                  <h3>{g.label}</h3>
                  <div className="right">
                    <span>
                      {g.items.length} {plural(g.items.length, 'фото', 'фото', 'фото')}
                    </span>
                  </div>
                </div>
                <div className="photo-grid">
                  {g.items.map((m) => (
                    <PhotoTile
                      key={m.id}
                      m={m}
                      selecting={bulk.active}
                      checked={bulk.isSelected(m.id)}
                      onToggle={(shift) => bulk.toggle(m.id, shift)}
                      onOpen={(mm) => { bulk.setAnchor(mm.id); setLightbox(photos.findIndex((p) => p.id === mm.id)); }}
                      onMenu={(e, mm) => bulk.openMenu(e, mm.id) || actionsCtx.openMenu(e, mm)}
                    />
                  ))}
                </div>
              </div>
            ))}
            {error && <div className="sys-banner err" role="alert">{error.message}<button className="btn text" onClick={retry}>Повторить</button></div>}
            <div ref={sentinelRef} className="infinite-sentinel">
              {loading && photos.length > 0 && <Loading label="Загрузка…" />}
            </div>
          </>
        ))}
      </div>

      {lightbox !== null && <Lightbox items={photos} index={lightbox} actions={actionsCtx.api} onClose={() => setLightbox(null)} />}
      {deepMedia && <Lightbox media={deepMedia} actions={actionsCtx.api} onClose={() => { setDeepMedia(null); navigate('/photos', { replace: true }); }} />}
    </>
  );
}
