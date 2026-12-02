import { ImageEditor } from '@/components/image-editor';

import { profileErrorMessage } from './profile-errors';
import type { OwnProfile, ProfileImage } from './profile-model';
import { useProfileImageEditor } from './profile-queries';

export function ProfileImageEditor({
  profile,
  purpose,
}: {
  profile: OwnProfile;
  purpose: ProfileImage;
}) {
  const upload = useProfileImageEditor(profile.id, purpose);
  return (
    <ImageEditor
      displayName={profile.displayName}
      url={purpose === 'avatar' ? profile.avatarUrl : profile.coverUrl}
      purpose={purpose}
      pending={upload.isPending}
      change={upload.mutateAsync}
      formatFailure={profileErrorMessage}
    />
  );
}
