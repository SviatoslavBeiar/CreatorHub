import { useId, useState } from 'react';
import { chartCoordinates } from './analytics-format';

const calendarFormat = new Intl.DateTimeFormat(undefined, {
  month: 'short',
  day: 'numeric',
  timeZone: 'UTC',
});

function shortDate(date: string) {
  return calendarFormat.format(new Date(`${date}T00:00:00Z`));
}

export function TrendChart({
  title,
  dates,
  values,
  format,
}: {
  title: string;
  dates: string[];
  values: bigint[];
  format: (value: bigint) => string;
}) {
  const label = useId();
  const detail = useId();
  const [offset, setOffset] = useState<number>();
  const { peak, points } = chartCoordinates(values);
  const selected = Math.min(offset ?? values.length - 1, values.length - 1);
  const point = points[selected];
  const selectedDate = dates[selected];
  const selectedValue = values[selected];
  const ticks = [...new Set([dates.at(0), dates.at(-1)])].filter(
    (date) => date !== undefined,
  );
  const peakLabels =
    peak > 1n ? [peak, peak / 2n, 0n] : peak > 0n ? [peak, 0n] : [0n];
  const shape = `polygon(0% 100%, ${points.map(({ x, y }) => `${x}% ${y}%`).join(', ')}, 100% 100%)`;
  return (
    <figure className="analytics-chart" aria-labelledby={label}>
      <figcaption id={label}>{title}</figcaption>
      {peak === 0n ||
      point === undefined ||
      selectedDate === undefined ||
      selectedValue === undefined ? (
        <p className="muted">No activity in this period.</p>
      ) : (
        <>
          <div className="analytics-plot" aria-hidden="true">
            <div className="analytics-y-labels">
              {peakLabels.map((value) => (
                <span key={String(value)}>{format(value)}</span>
              ))}
            </div>
            <div className="analytics-plot-field">
              {points.length > 1 && (
                <div className="analytics-area" style={{ clipPath: shape }} />
              )}
              <span
                className="analytics-chart-marker"
                style={{ left: `${point.x}%`, top: `${point.y}%` }}
              />
            </div>
            <div className="analytics-x-labels">
              {ticks.map((date) => (
                <span key={date}>{shortDate(date)}</span>
              ))}
            </div>
          </div>
          <label className="analytics-chart-control">
            <span>Explore {title.toLowerCase()}</span>
            <input
              type="range"
              min={0}
              max={dates.length - 1}
              value={selected}
              aria-describedby={detail}
              aria-valuetext={`${shortDate(selectedDate)}, ${format(selectedValue)}`}
              onChange={(event) => setOffset(event.currentTarget.valueAsNumber)}
            />
          </label>
          <p id={detail} className="analytics-chart-reading">
            <time dateTime={selectedDate}>{shortDate(selectedDate)}</time>{' '}
            <strong>{format(selectedValue)}</strong>
          </p>
        </>
      )}
    </figure>
  );
}

export function BreakdownChart({
  title,
  entries,
  empty,
}: {
  title: string;
  entries: { key: string; label: string; value: number }[];
  empty: string;
}) {
  const label = useId();
  const peak = Math.max(0, ...entries.map((entry) => entry.value));
  return (
    <figure className="analytics-chart" aria-labelledby={label}>
      <figcaption id={label}>{title}</figcaption>
      {peak > 0 ? (
        <ul className="analytics-bars">
          {entries.map((entry) => (
            <li key={entry.key}>
              <span>{entry.label}</span>
              <span className="analytics-bar-track" aria-hidden="true">
                <span style={{ width: `${(entry.value / peak) * 100}%` }} />
              </span>
              <strong>{entry.value.toLocaleString()}</strong>
            </li>
          ))}
        </ul>
      ) : (
        <p className="muted">{empty}</p>
      )}
    </figure>
  );
}
