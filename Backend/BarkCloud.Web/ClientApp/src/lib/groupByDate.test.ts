import { describe, expect, it } from 'vitest';
import { groupByDate } from './format';

describe('groupByDate', () => {
  const items = [
    { id: 'a', createdAt: '2026-03-01T10:00:00Z', takenAt: '2020-05-06T23:30:00Z' },
    { id: 'b', createdAt: '2026-03-01T11:00:00Z', takenAt: '2020-05-06T00:10:00Z' },
    { id: 'c', createdAt: '2019-01-02T12:00:00Z', takenAt: null },
  ];

  it('по дате создания берёт день съёмки без сдвига пояса, а без неё день загрузки', () => {
    const groups = groupByDate(items, true);
    expect(groups.map((g) => g.items.map((i) => i.id))).toEqual([['a', 'b'], ['c']]);
    expect(groups[0].label).toContain('6 мая');
  });

  it('по умолчанию группирует по дате загрузки', () => {
    expect(groupByDate(items).map((g) => g.items.map((i) => i.id))).toEqual([['a', 'b'], ['c']]);
    expect(groupByDate(items)[0].label).toContain('1 марта');
  });
});
