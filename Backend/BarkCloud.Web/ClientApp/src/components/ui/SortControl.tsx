import { Icon } from '../Icon';
import { defaultDesc, SORT_LABELS, type Sort, type SortField } from '../../lib/sort';
import { Select } from './Select';

/** Выбор поля сортировки и кнопка смены направления. */
export function SortControl({ value, fields, onChange, disabled }: {
  value: Sort;
  fields: readonly SortField[];
  onChange: (next: Sort) => void;
  disabled?: boolean;
}) {
  const direction = value.desc ? 'По убыванию' : 'По возрастанию';
  return (
    <div className="sort-control">
      <Select
        aria-label="Сортировка"
        value={value.field}
        options={fields.map((field) => ({ value: field, label: SORT_LABELS[field] }))}
        onChange={(field) => onChange({ field, desc: defaultDesc(field) })}
        disabled={disabled}
      />
      <button
        type="button"
        className="icon-btn"
        title={direction}
        aria-label={`Направление сортировки: ${direction.toLowerCase()}`}
        disabled={disabled}
        onClick={() => onChange({ ...value, desc: !value.desc })}
      >
        <Icon.arrow size={18} style={{ transform: `rotate(${value.desc ? 90 : -90}deg)` }} />
      </button>
    </div>
  );
}
