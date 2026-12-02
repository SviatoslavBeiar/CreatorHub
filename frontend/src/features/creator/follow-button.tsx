import { useRef, useState } from 'react';

import { Button } from '@/components/button';
import { FeedbackMessage } from '@/components/feedback-message';

import { creatorErrorMessage } from './creator-errors';
import { useFollowCreator } from './creator-queries';

export function FollowButton({
  slug,
  following,
}: {
  slug: string;
  following: boolean;
}) {
  const [error, setError] = useState('');
  const pending = useRef(false);
  const follow = useFollowCreator(slug);

  async function toggle() {
    if (pending.current) return;
    pending.current = true;
    setError('');
    try {
      await follow.mutateAsync(!following);
    } catch (failure) {
      setError(creatorErrorMessage(failure));
    } finally {
      pending.current = false;
    }
  }

  return (
    <div className="creator-follow-action">
      <Button
        className={following ? 'button-outline' : 'button-primary'}
        aria-pressed={following}
        disabled={follow.isPending}
        onClick={() => void toggle()}
      >
        {follow.isPending ? 'Saving…' : following ? 'Unfollow' : 'Follow'}
      </Button>
      {error && <FeedbackMessage error>{error}</FeedbackMessage>}
    </div>
  );
}
