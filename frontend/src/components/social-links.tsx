import { platformNames, type SocialLink } from '@/shared/lib/social-links';

export function SocialLinks({ links }: { links: SocialLink[] }) {
  if (links.length === 0) return <p className="muted">No links yet.</p>;
  return (
    <ul className="profile-links">
      {links.map((link) => (
        <li key={link.url}>
          <a
            className="text-link"
            href={link.url}
            target="_blank"
            rel="noopener noreferrer"
            referrerPolicy="no-referrer"
          >
            {platformNames[link.platform]}
            <span className="muted profile-link-domain">
              {' '}
              · {new URL(link.url).hostname}
            </span>
          </a>
        </li>
      ))}
    </ul>
  );
}
