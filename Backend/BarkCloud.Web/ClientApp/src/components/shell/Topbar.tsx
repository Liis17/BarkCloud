import React from 'react';
import { useTextSearchOpen } from '../../hooks/useTextSearchOpen';
import { useLocation, useNavigate } from 'react-router-dom';
import { Icon } from '../Icon';
import { SearchField } from '../ui/TextField';
import { UploadIndicator } from '../upload/UploadIndicator';
import { apiGet } from '../../lib/api';
import { searchHitIconName, SECTION_LABEL, type SearchHit, type SearchResponse } from '../../lib/search';
import { isTextEntry, overlayOpen } from '../../lib/keyboard';
import type { PageHeader } from '../../hooks/usePageHeader';

const LISTBOX_ID = 'global-search-results';

/** Глобальный поиск. Запросы отменяются, чтобы устаревшая подсказка не перезаписала новую. */
export function Topbar({ kicker, title, actions }: PageHeader) {
  const navigate = useNavigate();
  const { openSearchResult, textViewer } = useTextSearchOpen();
  const location = useLocation();
  const [q, setQ] = React.useState('');
  const [data, setData] = React.useState<SearchResponse | null>(null);
  const [open, setOpen] = React.useState(false);
  const [loading, setLoading] = React.useState(false);
  const [error, setError] = React.useState<string | null>(null);
  const [active, setActive] = React.useState(-1);
  const inputRef = React.useRef<HTMLInputElement | null>(null);

  // «/» — переход в поиск с любой страницы приложения (code Slash — та же клавиша в русской раскладке).
  React.useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== '/' && e.code !== 'Slash') return;
      if (e.ctrlKey || e.metaKey || e.altKey || (e.shiftKey && e.key !== '/') || isTextEntry(e.target) || overlayOpen()) return;
      e.preventDefault();
      inputRef.current?.focus();
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, []);

  const query = q.trim();
  // Ограничение дублируется на клиенте: даже ошибочный ответ API не раздует подсказку.
  const displaySections = React.useMemo(() => data?.sections
    .map((section) => ({ ...section, items: section.items.slice(0, 3) }))
    .filter((section) => section.items.length > 0 || section.unavailable) || [], [data]);
  const hits = React.useMemo(() => displaySections.flatMap((section) => section.items), [displaySections]);

  React.useEffect(() => {
    setQ(new URLSearchParams(location.search).get('q') || '');
  }, [location.pathname, location.search]);

  React.useEffect(() => {
    if (query.length < 2 || !open) {
      setData(null);
      setLoading(false);
      return;
    }
    const controller = new AbortController();
    const timeout = window.setTimeout(() => {
      setLoading(true);
      setError(null);
      apiGet<SearchResponse>('/api/search/suggest?q=' + encodeURIComponent(query), { signal: controller.signal })
        .then((response) => {
          if (!controller.signal.aborted) {
            setData(response);
            setActive(-1);
          }
        })
        .catch((e: Error) => {
          if (!controller.signal.aborted) setError(e.message || 'Не удалось выполнить поиск');
        })
        .finally(() => {
          if (!controller.signal.aborted) setLoading(false);
        });
    }, 250);
    return () => {
      window.clearTimeout(timeout);
      controller.abort();
    };
  }, [query, open]);

  function openAll() {
    if (query.length >= 2) {
      const next = new URLSearchParams();
      if (location.pathname === '/search') {
        const current = new URLSearchParams(location.search);
        current.getAll('tag').forEach((id) => next.append('tag', id));
        const rating = current.get('rating');
        if (rating) next.set('rating', rating);
      }
      next.set('q', query);
      navigate('/search?' + next.toString());
    }
    setOpen(false);
  }

  function choose(hit: SearchHit) {
    setOpen(false);
    openSearchResult(hit);
  }

  function onKeyDown(event: React.KeyboardEvent<HTMLInputElement>) {
    if (event.key === 'Escape') {
      setOpen(false);
      setActive(-1);
      return;
    }
    if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      if (query.length < 2) return;
      event.preventDefault();
      const count = hits.length + 1; // Последний «вариант» — полная выдача.
      setOpen(true);
      setActive((current) => {
        if (event.key === 'ArrowDown') return current >= count - 1 ? 0 : current + 1;
        return current <= 0 ? count - 1 : current - 1;
      });
      return;
    }
    if (event.key === 'Enter') {
      event.preventDefault();
      if (active >= 0 && active < hits.length) choose(hits[active]);
      else openAll();
    }
  }

  const showMenu = open && query.length >= 2;
  return (
    <header className="topbar">
      <div className="tb-title">
        {kicker && <div className="tb-kicker">{kicker}</div>}
        <div className="tb-h1">{title}</div>
      </div>
      <div className="tb-search" onBlur={(event) => {
        if (!event.currentTarget.contains(event.relatedTarget as Node | null)) setOpen(false);
      }}>
        <SearchField
          ref={inputRef}
          containerClassName="tb-search-control"
          label="Поиск по BarkCloud"
          leading={<Icon.search size={20} />}
          role="combobox"
          aria-autocomplete="list"
          aria-expanded={showMenu}
          aria-controls={LISTBOX_ID}
          aria-activedescendant={active >= 0 ? `${LISTBOX_ID}-${active}` : undefined}
          placeholder="Поиск по BarkCloud"
          value={q}
          onFocus={() => setOpen(true)}
          onChange={(e) => {
            setQ(e.target.value);
            setOpen(true);
            setActive(-1);
          }}
          onKeyDown={onKeyDown}
        />
        <span className="kbd">⌘ K</span>
        {showMenu && (
          <div className="search-suggest" id={LISTBOX_ID} role="listbox" aria-label="Результаты поиска">
            {loading && <div className="search-suggest-state">Ищем…</div>}
            {!loading && error && <div className="search-suggest-state error">{error}</div>}
            {!loading && !error && hits.length === 0 && <div className="search-suggest-state">Ничего не найдено</div>}
            {!loading && displaySections.map((section) => (
              <div className="search-suggest-group" key={section.key}>
                <div className="search-suggest-label">{SECTION_LABEL[section.key]}</div>
                {section.unavailable ? (
                  <div className="search-suggest-unavailable">Временно недоступно</div>
                ) : section.items.map((hit) => {
                  const index = hits.indexOf(hit);
                  return (
                    <button
                      type="button"
                      id={`${LISTBOX_ID}-${index}`}
                      role="option"
                      aria-selected={active === index}
                      className={'search-suggest-hit' + (active === index ? ' active' : '')}
                      key={`${hit.kind}:${hit.id}`}
                      onMouseDown={(e) => e.preventDefault()}
                      onClick={() => choose(hit)}
                    >
                      <HitGlyph hit={hit} />
                      <span className="search-suggest-copy"><b>{hit.title}</b>{hit.subtitle && <small>{hit.subtitle}</small>}</span>
                      {hit.favorite && <span className="search-favorite" aria-label="Избранное">★</span>}
                    </button>
                  );
                })}
              </div>
            ))}
            <button
              type="button"
              id={`${LISTBOX_ID}-${hits.length}`}
              role="option"
              aria-selected={active === hits.length}
              className={'search-all' + (active === hits.length ? ' active' : '')}
              onMouseDown={(e) => e.preventDefault()}
              onClick={openAll}
            >Все результаты по «{query}»</button>
          </div>
        )}
      </div>
      <div className="tb-actions">
        {actions}
        <UploadIndicator />
        <button className="icon-btn" title="Уведомления">
          <Icon.bell size={22} />
          <span className="dot-badge" />
        </button>
      </div>
      {textViewer}
    </header>
  );
}

function HitGlyph({ hit }: { hit: SearchHit }) {
  const Glyph = Icon[searchHitIconName(hit)];
  return <span className="search-hit-glyph">
    {hit.previewUrl ? <img src={hit.previewUrl} alt="" /> : <Glyph size={18} />}
  </span>;
}
