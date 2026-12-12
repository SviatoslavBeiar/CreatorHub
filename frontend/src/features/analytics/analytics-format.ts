export function chartCoordinates(values: bigint[]) {
  const peak = values.reduce((max, value) => (value > max ? value : max), 0n);
  return {
    peak,
    points: values.map((value, index) => ({
      x: values.length <= 1 ? 50 : (index * 100) / (values.length - 1),
      y:
        peak === 0n || value <= 0n
          ? 100
          : 100 - Number((value * 10_000n) / peak) / 100,
    })),
  };
}

export function formatInstant(instant: string, timezone: string) {
  return new Intl.DateTimeFormat(undefined, {
    dateStyle: 'medium',
    timeStyle: 'short',
    timeZone: timezone,
  }).format(new Date(instant));
}
