import type { Currency, PublicPrice } from './membership-api';

export function parseMinorAmount(
  input: string,
  maximum: number,
): number | undefined {
  const match = /^(\d{1,8})(?:[.,](\d{1,2}))?$/.exec(input.trim());
  const whole = match?.[1];
  if (!whole) return undefined;
  const minor =
    BigInt(whole) * 100n + BigInt((match?.[2] ?? '').padEnd(2, '0'));
  return minor > 0n && minor <= BigInt(maximum) ? Number(minor) : undefined;
}

export function amountInput(amountMinor: number): string {
  const minor = BigInt(amountMinor);
  return `${minor / 100n}.${String(minor % 100n).padStart(2, '0')}`;
}

const formatters = new Map<Currency, Intl.NumberFormat>();
const digits = new Intl.NumberFormat(undefined, {
  minimumIntegerDigits: 2,
  useGrouping: false,
});

export function formatMoney({
  amountMinor,
  currency,
}: Pick<PublicPrice, 'currency'> & { amountMinor: number | string }): string {
  let formatter = formatters.get(currency);
  if (!formatter) {
    formatter = new Intl.NumberFormat(undefined, {
      style: 'currency',
      currency,
      currencyDisplay: 'code',
      minimumFractionDigits: 2,
      maximumFractionDigits: 2,
    });
    formatters.set(currency, formatter);
  }
  const minor = BigInt(amountMinor);
  const whole = minor / 100n;
  const absoluteFraction = (minor < 0n ? -minor : minor) % 100n;
  return formatter
    .formatToParts(minor < 0n && whole === 0n ? -0 : whole)
    .map((part) =>
      part.type === 'fraction' ? digits.format(absoluteFraction) : part.value,
    )
    .join('');
}
