import { Button } from '@/components/button';
import {
  isSocialPlatform,
  platformNames,
  socialPlatforms,
  type SocialLink,
} from '@/shared/lib/social-links';

export function SocialLinkFields({
  links,
  update,
  invalid,
}: {
  links: SocialLink[];
  update: (links: SocialLink[]) => void;
  invalid: boolean;
}) {
  function change(index: number, patch: Partial<SocialLink>) {
    update(
      links.map((link, position) =>
        position === index ? { ...link, ...patch } : link,
      ),
    );
  }

  return (
    <fieldset className="profile-link-editor">
      <legend>Social links</legend>
      {links.map((entry, index) => (
        <div className="profile-link-row" key={index}>
          <label className="staff-field">
            Platform {index + 1}
            <select
              value={entry.platform}
              onChange={(event) => {
                const platform = event.currentTarget.value;
                if (isSocialPlatform(platform)) change(index, { platform });
              }}
            >
              {socialPlatforms.map((platform) => (
                <option key={platform} value={platform}>
                  {platformNames[platform]}
                </option>
              ))}
            </select>
          </label>
          <label className="staff-field">
            URL {index + 1}
            <input
              type="url"
              aria-invalid={invalid}
              value={entry.url}
              placeholder="https://example.com"
              maxLength={2048}
              onChange={(event) =>
                change(index, { url: event.currentTarget.value })
              }
            />
          </label>
          <Button
            className="button-outline"
            aria-label={`Remove social link ${index + 1}`}
            onClick={() =>
              update(links.filter((_, position) => position !== index))
            }
          >
            Remove
          </Button>
        </div>
      ))}
      <div>
        <Button
          className="button-outline"
          disabled={links.length >= 8}
          onClick={() => update([...links, { platform: 'WEBSITE', url: '' }])}
        >
          Add social link
        </Button>
      </div>
    </fieldset>
  );
}
