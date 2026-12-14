import { useState } from 'react';
import { Link, useSearchParams } from 'react-router';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';
import {
  AdminDate,
  StaffPagination,
  WorkspaceData,
} from '@/features/admin/admin-ui';
import {
  readFilterForm,
  readPageNumber,
  setPageNumber,
  toLocalDateTime,
} from '@/features/admin/filter-params';
import { useWorkspaceQuery } from '@/features/admin/workspace-query';
import { listCases, type CaseFilters } from '@/features/moderation/cases-api';
import {
  caseStatuses,
  isCaseStatus,
  isReportCategory,
  isReportTarget,
  reportCategories,
  reportTargets,
} from '@/features/moderation/report-model';
import { isInstant, isUuid } from '@/shared/api/response-values';

const filterNames = [
  'status',
  'targetType',
  'category',
  'query',
  'from',
  'to',
] as const;

function readFilters(params: URLSearchParams): CaseFilters {
  const status = params.get('status');
  const targetType = params.get('targetType');
  const category = params.get('category');
  const query = params.get('query');
  const from = params.get('from');
  const to = params.get('to');
  return {
    page: readPageNumber(params),
    status: isCaseStatus(status) ? status : undefined,
    targetType: isReportTarget(targetType) ? targetType : undefined,
    category: isReportCategory(category) ? category : undefined,
    query: isUuid(query) ? query : undefined,
    from: isInstant(from) ? from : undefined,
    to: isInstant(to) ? to : undefined,
  };
}

export function ModerationCasesPage() {
  const [params, setParams] = useSearchParams();
  const [error, setError] = useState('');
  const filters = readFilters(params);
  const cases = useWorkspaceQuery(
    'moderation',
    ['cases', filters],
    (token, signal) => listCases(token, filters, signal),
  );

  function applyFilters(form: HTMLFormElement) {
    const next = readFilterForm(form, filterNames);
    if (next.has('query') && !isUuid(next.get('query'))) {
      setError('Enter the full case, target, or owner UUID.');
      return;
    }
    for (const key of ['from', 'to']) {
      const value = next.get(key);
      if (!value) continue;
      if (!isInstant(value)) {
        setError('Enter a valid date and time.');
        return;
      }
      next.set(key, new Date(value).toISOString());
    }
    const from = next.get('from');
    const to = next.get('to');
    if (from && to && Date.parse(from) >= Date.parse(to)) {
      setError('Choose an end date and time after the start.');
      return;
    }
    setError('');
    setParams(next);
  }

  return (
    <div className="page-stack staff-page">
      <header className="page-heading">
        <h1>Moderation cases</h1>
        <p>Review reports and record moderation decisions.</p>
      </header>
      <section className="surface" aria-label="Filter moderation cases">
        <form
          className="staff-filters audit-filters"
          key={JSON.stringify(filterNames.map((name) => filters[name]))}
          onSubmit={(event) => {
            event.preventDefault();
            applyFilters(event.currentTarget);
          }}
        >
          <label className="staff-field">
            Status
            <select name="status" defaultValue={filters.status ?? ''}>
              <option value="">All statuses</option>
              {Object.entries(caseStatuses).map(([value, name]) => (
                <option key={value} value={value}>
                  {name}
                </option>
              ))}
            </select>
          </label>
          <label className="staff-field">
            Target type
            <select name="targetType" defaultValue={filters.targetType ?? ''}>
              <option value="">All targets</option>
              {Object.entries(reportTargets).map(([value, name]) => (
                <option key={value} value={value}>
                  {name}
                </option>
              ))}
            </select>
          </label>
          <label className="staff-field">
            Report category
            <select name="category" defaultValue={filters.category ?? ''}>
              <option value="">All categories</option>
              {Object.entries(reportCategories).map(([value, name]) => (
                <option key={value} value={value}>
                  {name}
                </option>
              ))}
            </select>
          </label>
          <label className="staff-field">
            Case, target, or owner ID
            <input
              name="query"
              type="search"
              maxLength={36}
              defaultValue={filters.query}
            />
          </label>
          <label className="staff-field">
            Created on or after
            <input
              name="from"
              type="datetime-local"
              defaultValue={filters.from ? toLocalDateTime(filters.from) : ''}
            />
          </label>
          <label className="staff-field">
            Created before
            <input
              name="to"
              type="datetime-local"
              defaultValue={filters.to ? toLocalDateTime(filters.to) : ''}
            />
          </label>
          <div className="button-row">
            <Button className="button-primary" type="submit">
              Apply filters
            </Button>
            <Button
              className="button-outline"
              onClick={() => {
                setError('');
                setParams({});
              }}
            >
              Clear
            </Button>
          </div>
        </form>
        {error && <FeedbackMessage error>{error}</FeedbackMessage>}
      </section>
      <WorkspaceData query={cases} loading="Loading moderation cases…">
        {(result) => (
          <section className="surface" aria-label="Moderation case results">
            {result.items.length ? (
              <ul className="staff-list">
                {result.items.map((item) => (
                  <li key={item.id}>
                    <div className="staff-list-heading">
                      <h2>{reportTargets[item.targetType]} case</h2>
                      <span className="badge">{caseStatuses[item.status]}</span>
                    </div>
                    <p className="muted">
                      <AdminDate value={item.createdAt} /> · {item.reportCount}{' '}
                      {item.reportCount === 1 ? 'report' : 'reports'}
                    </p>
                    {item.platformRestricted && (
                      <p>Hidden by platform moderation</p>
                    )}
                    <Link
                      className="text-link break-all"
                      to={`/moderation/cases/${item.id}`}
                      aria-label={`View case ${item.id}`}
                    >
                      {item.id}
                    </Link>
                  </li>
                ))}
              </ul>
            ) : (
              <p className="muted">No moderation cases match these filters.</p>
            )}
            <StaffPagination
              label="Moderation case pages"
              result={result}
              setPage={(page) =>
                setParams((current) => setPageNumber(current, page))
              }
            />
          </section>
        )}
      </WorkspaceData>
    </div>
  );
}
