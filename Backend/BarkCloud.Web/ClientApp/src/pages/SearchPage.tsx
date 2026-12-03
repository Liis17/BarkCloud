import React from 'react';
import { useTextSearchOpen } from '../hooks/useTextSearchOpen';
import { MediaThumb } from '../components/media/MediaThumb';
import { Lightbox } from '../components/media/Lightbox';
import { useAudioPlayer } from '../hooks/useAudioPlayer';
import { useLocation, useNavigate } from 'react-router-dom';
import { Icon } from '../components/Icon';
import { Loading } from '../components/ui/EmptyState';
import { usePageHeader } from '../hooks/usePageHeader';
import { useSearchHitMenu } from '../hooks/useSearchHitMenu';
import { useToast } from '../hooks/useToast';
import { apiGet } from '../lib/api';
import { isGridSection, matchLabel, searchHitIconName, searchHitToCardFile, searchHitToTrack, SECTION_LABEL, type SearchFilterOptions, type SearchFilterTag, type SearchHit, type SearchHitKind, type SearchResponse, type SearchSection, type SearchSectionKey } from '../lib/search';
import { tagStyle } from '../lib/tags';
import type { CardFile } from '../lib/types';

const ORDER: SearchSectionKey[] = ['photos', 'videos', 'files', 'tracks', 'albums', 'playlists', 'folders', 'shared', 'trash', 'torrents'];

/** Секция, чьи загруженные результаты листает Lightbox; трек открывается отдельно — мини-плеером. */
const MEDIA_SECTION: Partial<Record<SearchHitKind, SearchSectionKey>> = { photo: 'photos', video: 'videos' };

type SectionState = SearchSection & { loadingMore?: boolean; error?: string };

type HitMenuHandler = (e: React.MouseEvent, hit: SearchHit) => void;

const sameHit = (a: SearchHit, b: SearchHit) => a.kind === b.kind && a.id === b.id;

export function SearchPage() {
  const location = useLocation();
  const navigate = useNavigate();
  const player = useAudioPlayer();
  const params = new URLSearchParams(location.search);
  const q = params.get('q')?.trim() || '';
  const selectedTagIds = [...new Set(params.getAll('tag'))];
  const rawRating = Number(params.get('rating'));
  const selectedRating = Number.isInteger(rawRating) && rawRating >= 1 && rawRating <= 5 ? rawRating : null;
  const hasFilters = selectedTagIds.length > 0 || selectedRating !== null;
  const canSearch = q.length >= 2 || q.length === 0 && hasFilters;
  const filterKey = JSON.stringify([selectedTagIds, selectedRating]);
  /** Выбранный раздел живёт в URL (`section`), чтобы «Назад» возвращал к той же выборке. */
  const sectionParam = params.get('section');
  const [sections, setSections] = React.useState<SectionState[] | null>(null);
  const [error, setError] = React.useState<string | null>(null);
  const [filterTags, setFilterTags] = React.useState<SearchFilterTag[]>([]);
  const [filterLoading, setFilterLoading] = React.useState(true);
  const [filterError, setFilterError] = React.useState<string | null>(null);
  const [filterReload, setFilterReload] = React.useState(0);
  const [searchRevision, setSearchRevision] = React.useState(0);
  /** Открытый в Lightbox файл и его секция: листание идёт по уже загруженным результатам этой секции. */
  const [lightbox, setLightbox] = React.useState<{ section: SearchSectionKey; fileId: string } | null>(null);
  const [toastNode, toast] = useToast();
  /** Контроллер текущей фразы: дозагрузка секций отменяется и игнорируется вместе с основным поиском. */
  const searchController = React.useRef<AbortController | null>(null);
  const refreshData = React.useCallback(() => {
    setSearchRevision((current) => current + 1);
    setFilterReload((current) => current + 1);
  }, []);

  function patchHit(hit: SearchHit, patch: Partial<SearchHit>) {
    setSections((current) => current?.map((section) => ({ ...section, items: section.items.map((item) => sameHit(item, hit) ? { ...item, ...patch } : item) })) || null);
  }
  function removeHit(hit: SearchHit) {
    setSections((current) => current?.map((section) => ({ ...section, items: section.items.filter((item) => !sameHit(item, hit)) })) || null);
  }

  /** Фото/видео открываются Lightbox-ом поверх поиска, трек — в общем мини-плеере; маршрут не меняется. */
  function openMediaFromSearch(hit: SearchHit): boolean {
    const section = MEDIA_SECTION[hit.kind];
    if (section && hit.fileId) {
      setLightbox({ section, fileId: hit.fileId });
      return true;
    }
    if (hit.kind === 'track' && hit.fileId) {
      player.playTrack(searchHitToTrack(hit));
      return true;
    }
    return false;
  }

  const { openSearchResult, textViewer } = useTextSearchOpen(openMediaFromSearch);
  const { overlay, openMenu } = useSearchHitMenu({
    toast,
    onOpen: openSearchResult,
    onRenamed: (hit, title) => patchHit(hit, { title }),
    onRemoved: removeHit,
    onPatched: patchHit,
    onSearchMetadataSaved: refreshData,
  });

  usePageHeader(() => ({
    title: q ? `Поиск: ${q}` : 'Поиск',
    documentTitle: q ? `Поиск «${q}»` : 'Поиск',
    kicker: <><span>Библиотека</span><span className="sep">/</span><span className="cur">Поиск</span></>,
  }), [q]);

  React.useEffect(() => {
    const controller = new AbortController();
    setFilterLoading(true);
    setFilterError(null);
    apiGet<SearchFilterOptions>('/api/search/filters', { signal: controller.signal })
      .then((response) => {
        if (!controller.signal.aborted) setFilterTags(response.tags || []);
      })
      .catch((e: Error) => {
        if (!controller.signal.aborted) setFilterError(e.message || 'Не удалось загрузить фильтры');
      })
      .finally(() => { if (!controller.signal.aborted) setFilterLoading(false); });
    return () => controller.abort();
  }, [filterReload]);

  React.useEffect(() => {
    if (!canSearch) {
      setSections([]);
      setError(null);
      setLightbox(null);
      return;
    }
    const controller = new AbortController();
    searchController.current = controller;
    setSections(null);
    setError(null);
    setLightbox(null);
    const searchParams = new URLSearchParams();
    if (q) searchParams.set('q', q);
    selectedTagIds.forEach((id) => searchParams.append('tag', id));
    if (selectedRating !== null) searchParams.set('rating', String(selectedRating));
    apiGet<SearchResponse>('/api/search?' + searchParams.toString(), { signal: controller.signal })
      .then((response) => {
        if (!controller.signal.aborted) {
          const ordered = [...response.sections].sort((a, b) => ORDER.indexOf(a.key) - ORDER.indexOf(b.key));
          setSections(ordered);
        }
      })
      .catch((e: Error) => {
        if (!controller.signal.aborted) setError(e.message || 'Не удалось выполнить поиск');
      });
    return () => controller.abort();
  }, [q, filterKey, canSearch, searchRevision]);

  function searchUrl(section?: SearchSectionKey, cursor?: string) {
    const searchParams = new URLSearchParams();
    if (q) searchParams.set('q', q);
    selectedTagIds.forEach((id) => searchParams.append('tag', id));
    if (selectedRating !== null) searchParams.set('rating', String(selectedRating));
    if (section) searchParams.set('section', section);
    if (cursor) searchParams.set('cursor', cursor);
    return '/api/search?' + searchParams.toString();
  }

  function updateFilters(tagIds: string[], rating: number | null) {
    const next = new URLSearchParams(location.search);
    next.delete('tag');
    tagIds.forEach((id) => next.append('tag', id));
    if (rating === null) next.delete('rating');
    else next.set('rating', String(rating));
    next.delete('section');
    navigate({ search: next.toString() ? `?${next.toString()}` : '' });
  }

  async function loadMore(section: SectionState) {
    const controller = searchController.current;
    if (!controller || controller.signal.aborted || section.loadingMore || !section.hasMore || !section.nextCursor) return;
    setSections((current) => current?.map((item) => item.key === section.key ? { ...item, loadingMore: true, error: undefined } : item) || null);
    try {
      const response = await apiGet<SearchResponse>(searchUrl(section.key, section.nextCursor), { signal: controller.signal });
      if (controller.signal.aborted) return;
      const updated = response.sections.find((item) => item.key === section.key);
      if (!updated) throw new Error('Секция поиска недоступна');
      setSections((current) => current?.map((item) => item.key === section.key
        ? { ...updated, items: [...item.items, ...updated.items], loadingMore: false }
        : item) || null);
    } catch (e) {
      if (controller.signal.aborted) return;
      setSections((current) => current?.map((item) => item.key === section.key
        ? { ...item, loadingMore: false, error: (e as Error).message || 'Не удалось загрузить ещё результаты' }
        : item) || null);
    }
  }

  // Листание Lightbox — по уже загруженным результатам секции; записи одного файла не дублируются.
  const lightboxItems = React.useMemo<CardFile[] | null>(() => {
    if (!lightbox) return null;
    const seen = new Set<string>();
    const items: CardFile[] = [];
    for (const hit of sections?.find((section) => section.key === lightbox.section)?.items || []) {
      if (!(hit.kind === 'photo' || hit.kind === 'video') || !hit.fileId || seen.has(hit.fileId)) continue;
      seen.add(hit.fileId);
      items.push(searchHitToCardFile(hit));
    }
    return items;
  }, [lightbox, sections]);
  const lightboxIndex = lightbox && lightboxItems ? lightboxItems.findIndex((card) => card.id === lightbox.fileId) : -1;

  const visible = (sections || []).filter((section) => section.items.length > 0 || section.unavailable);
  // Переключатель — только по разделам с результатами; раздел из URL без результатов показывает «Все».
  const filterable = visible.filter((section) => section.items.length > 0);
  const activeKey = filterable.some((section) => section.key === sectionParam) ? sectionParam as SearchSectionKey : null;
  const shown = activeKey ? visible.filter((section) => section.key === activeKey) : visible;

  function selectSection(key: SearchSectionKey | null) {
    if (key === activeKey) return;
    const next = new URLSearchParams(location.search);
    if (key) next.set('section', key);
    else next.delete('section');
    navigate({ search: '?' + next.toString() });
  }

  const filterBar = <div className="search-filter-bar">
    <div className="search-filter-tags" role="group" aria-label="Фильтр по тегам">
      <span className="search-filter-label">Теги</span>
      {filterTags.map((tag) => <button type="button" key={tag.id}
        className={'search-filter-tag' + (selectedTagIds.includes(tag.id) ? ' active' : '')}
        style={tagStyle(tag.color)} aria-pressed={selectedTagIds.includes(tag.id)}
        onClick={() => updateFilters(selectedTagIds.includes(tag.id)
          ? selectedTagIds.filter((id) => id !== tag.id)
          : [...selectedTagIds, tag.id], selectedRating)}>
        <span className="tag-dot" />{tag.name}<span className="search-filter-count">{tag.fileCount}</span>
      </button>)}
      {filterLoading && <span className="search-filter-status" role="status">Загрузка…</span>}
      {filterError && <span className="search-filter-error" role="alert">{filterError}
        <button type="button" className="btn text" onClick={() => setFilterReload((current) => current + 1)}>Повторить</button>
      </span>}
      {!filterLoading && !filterError && filterTags.length === 0 && <span className="search-filter-status">Тегов пока нет</span>}
    </div>
    <div className="search-filter-rating" role="group" aria-label="Фильтр по рейтингу">
      <span className="search-filter-label">Рейтинг</span>
      {[1, 2, 3, 4, 5].map((value) => <button type="button" key={value}
        className={'search-filter-star' + (selectedRating === value ? ' active' : '')}
        aria-label={`Рейтинг ${value} из 5`} aria-pressed={selectedRating === value}
        onClick={() => updateFilters(selectedTagIds, selectedRating === value ? null : value)}>★</button>)}
    </div>
    {hasFilters && <button type="button" className="btn text search-filter-clear"
      onClick={() => updateFilters([], null)}>Сбросить всё</button>}
  </div>;

  return (
    <>
      <div className="search-page">
        {filterBar}
        {!canSearch ? <div className="search-page-empty"><Icon.search size={34} />
          <h2>{q ? 'Введите не менее двух символов' : 'Введите запрос или выберите тег/рейтинг'}</h2>
          <p>Искать можно по файлам, фото, музыке, альбомам, тегам и имени для поиска.</p>
        </div> : sections === null && !error ? <Loading /> : error ? (
          <div className="search-page-empty"><Icon.search size={34} /><h2>Поиск недоступен</h2><p>{error}</p>
            <button className="btn outlined" onClick={() => setSearchRevision((current) => current + 1)}>Повторить</button>
          </div>
        ) : visible.length === 0 ? (
          <div className="search-page-empty"><Icon.search size={34} /><h2>Ничего не найдено</h2>
            <p>{q ? 'Попробуйте другое имя, тег или имя исполнителя.' : 'По выбранным условиям файлов не найдено.'}</p>
          </div>
        ) : <>
          <div className="search-page-summary">{q ? `Результаты по «${q}»` : 'Файлы по выбранным фильтрам'}</div>
          {filterable.length > 1 && (
          <div className="chip-row search-section-filter" role="group" aria-label="Раздел поиска">
            <button type="button" className={'chip' + (activeKey === null ? ' active' : '')} aria-pressed={activeKey === null} onClick={() => selectSection(null)}>Все</button>
            {filterable.map((section) => (
              <button type="button" key={section.key} className={'chip' + (activeKey === section.key ? ' active' : '')} aria-pressed={activeKey === section.key} onClick={() => selectSection(section.key)}>
                {SECTION_LABEL[section.key]}<span className="count">{section.items.length}{section.hasMore ? '+' : ''}</span>
              </button>
            ))}
          </div>
          )}
          {shown.map((section) => (
          <section className="search-section" key={section.key}>
            <div className="search-section-head"><h2>{SECTION_LABEL[section.key]}</h2><span>{section.items.length}{section.hasMore ? '+' : ''}</span></div>
            {section.unavailable ? (
              <div className="search-section-unavailable">Раздел временно недоступен. Остальные результаты поиска показаны.</div>
            ) : isGridSection(section.key) ? (
              <div className="search-result-grid">{section.items.map((hit) => <GridHit key={`${hit.kind}:${hit.id}`} hit={hit} onOpen={() => openSearchResult(hit)} onMenu={openMenu} />)}</div>
            ) : (
              <div className="search-result-list">{section.items.map((hit) => <ListHit key={`${hit.kind}:${hit.id}`} hit={hit} onOpen={() => openSearchResult(hit)} onMenu={openMenu} />)}</div>
            )}
            {section.error && <div className="search-section-error">{section.error}</div>}
            {section.hasMore && !section.unavailable && <button className="btn outlined search-more" onClick={() => loadMore(section)} disabled={section.loadingMore}>{section.loadingMore ? 'Загружаем…' : 'Показать ещё'}</button>}
          </section>
          ))}
        </>}
      </div>
      {overlay}
      {toastNode}
      {textViewer}
      {lightboxItems && lightboxIndex >= 0 && (
        <Lightbox items={lightboxItems} index={lightboxIndex} onClose={() => setLightbox(null)} />
      )}
    </>
  );
}

function GridHit({ hit, onOpen, onMenu }: { hit: SearchHit; onOpen: () => void; onMenu: HitMenuHandler }) {
  return <button type="button" className="search-grid-hit" onClick={onOpen} onContextMenu={(e) => onMenu(e, hit)}>
    <HitPreview hit={hit} large />
    <span className="search-hit-title">{hit.title}</span>
    {hit.subtitle && <span className="search-hit-subtitle">{hit.subtitle}</span>}
    <MatchReason hit={hit} />
    {hit.favorite && <span className="search-favorite grid" aria-label="Избранное">★</span>}
  </button>;
}

function ListHit({ hit, onOpen, onMenu }: { hit: SearchHit; onOpen: () => void; onMenu: HitMenuHandler }) {
  return <button type="button" className="search-list-hit" onClick={onOpen} onContextMenu={(e) => onMenu(e, hit)}>
    <HitPreview hit={hit} />
    <span className="search-list-copy"><b>{hit.title}</b>{hit.subtitle && <small>{hit.subtitle}</small>}<MatchReason hit={hit} /></span>
    {hit.favorite && <span className="search-favorite" aria-label="Избранное">★</span>}
  </button>;
}

function MatchReason({ hit }: { hit: SearchHit }) {
  const label = matchLabel(hit);
  return label ? <span className="search-match-reason">Совпадение: {label}</span> : null;
}

function HitPreview({ hit, large = false }: { hit: SearchHit; large?: boolean }) {
  if (hit.mediaKind === 'photo' || hit.mediaKind === 'video') {
    return <MediaThumb
      className={'thumb search-hit-preview' + (large ? ' large' : '')}
      sizes={large ? '240px' : '44px'}
      colorPlaceholder
      media={{
        id: hit.fileId || hit.id,
        kind: hit.mediaKind,
        previews: hit.previewUrl ? [{ w: 512, target: 512, url: hit.previewUrl }] : [],
        placeholder: hit.placeholder,
      }}
    />;
  }
  const Glyph = Icon[searchHitIconName(hit)];
  return <span className={'search-hit-preview' + (large ? ' large' : '')}>{hit.previewUrl ? <img src={hit.previewUrl} alt="" /> : <Glyph size={large ? 30 : 20} />}</span>;
}
