export { isUuid } from '@/shared/api/response-values';

export function readPageNumber(params: URLSearchParams) {
  const raw = params.get('page');
  if (!raw || !/^\d+$/.test(raw)) return 0;
  const page = Number(raw);
  return page <= 2_147_483_647 ? page : 0;
}

export function setPageNumber(params: URLSearchParams, page: number) {
  const next = new URLSearchParams(params);
  if (page > 0) next.set('page', String(page));
  else next.delete('page');
  return next;
}

export function readFilterForm(
  form: HTMLFormElement,
  names: readonly string[],
) {
  const data = new FormData(form);
  const params = new URLSearchParams();
  for (const name of names) {
    const raw = data.get(name);
    if (typeof raw === 'string' && raw.trim()) params.set(name, raw.trim());
  }
  return params;
}

export function toLocalDateTime(instant: string) {
  const date = new Date(instant);
  const localMillis = date.getTime() - date.getTimezoneOffset() * 60_000;
  return new Date(localMillis).toISOString().slice(0, 16);
}
