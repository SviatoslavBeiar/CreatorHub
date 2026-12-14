import { useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';

import { ConfirmationDialog } from '@/components/confirmation-dialog';
import { useAuth } from '@/features/auth/auth-context';
import { messageFor } from '@/features/auth/auth-fields';
import { ApiError } from '@/shared/api/problem-details';

import {
  isReportCategory,
  reportCategories,
  reportExplanationLimit,
  reportTargets,
  type ReportCategory,
  type ReportResource,
} from './report-model';
import { submitReport } from './reports-api';

function reportError(error: unknown) {
  if (error instanceof ApiError) {
    switch (error.problem?.code) {
      case 'report_target_unavailable':
        return 'This item is no longer available to report.';
      case 'duplicate_report':
        return 'You have already submitted a report for this item.';
      case 'report_rate_limited':
        return 'You have reached the report limit. Try again later.';
    }
  }
  return messageFor(error);
}

export function ReportDialog({
  target,
  userId,
  dismiss,
  onSubmitted,
}: {
  target: ReportResource;
  userId: string;
  dismiss: () => void;
  onSubmitted: () => void;
}) {
  const { store } = useAuth();
  const client = useQueryClient();
  const [category, setCategory] = useState<ReportCategory>();
  const [explanation, setExplanation] = useState('');
  const details = explanation.trim();

  return (
    <ConfirmationDialog
      title={`Report ${reportTargets[target.targetType].toLowerCase()}`}
      description="Your report goes to the moderation team."
      confirmLabel="Submit report"
      confirmDisabled={!category || details.length > reportExplanationLimit}
      dismiss={dismiss}
      formatFailure={reportError}
      action={async () => {
        if (!category) return;
        await store.authorized((token) =>
          submitReport(token, {
            ...target,
            category,
            explanation: details || undefined,
          }),
        );
        void client.invalidateQueries({ queryKey: ['my-reports', userId] });
        onSubmitted();
      }}
    >
      <label className="staff-field">
        Reason for reporting
        <select
          value={category ?? ''}
          required
          onChange={(event) => {
            const value = event.currentTarget.value;
            setCategory(isReportCategory(value) ? value : undefined);
          }}
        >
          <option value="">Select a reason</option>
          {Object.entries(reportCategories).map(([value, name]) => (
            <option key={value} value={value}>
              {name}
            </option>
          ))}
        </select>
      </label>
      <label className="staff-field">
        Explanation (optional)
        <textarea
          maxLength={reportExplanationLimit}
          rows={4}
          value={explanation}
          onChange={(event) => setExplanation(event.currentTarget.value)}
        />
      </label>
    </ConfirmationDialog>
  );
}
