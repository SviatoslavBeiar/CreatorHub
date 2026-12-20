# CreatorHub frontend design

CreatorHub pairs editorial public pages with a restrained workspace. Public pages use a larger headline, concise copy and real creator content where the API supplies it. The authenticated workspace uses a narrower type scale, clear page actions and predictable section spacing. The landing artwork is an original generated illustration of printmaking. It does not depict a CreatorHub account.

## Theme and components

Semantic tokens live in [index.css](../frontend/src/index.css). The canvas, surface, primary and muted text, borders, strong control outlines, coral action and focus colors, and success, warning and error pairs have separate light and dark values. Layout widths, section spacing, radii, elevation and short transitions are shared. System typography keeps the first render independent of remote fonts. The landing headline uses the local serif stack for editorial emphasis. The illustration uses two local WebP sizes so the browser can choose a smaller transfer on mobile.

Use the existing button, feedback message, confirmation dialog, avatar, form and pagination components. Keep complex views inside their feature folders and reuse shared semantic tokens for local rules. Use real controls and links so keyboard and assistive-technology behavior stays native. Feedback messages announce errors and ordinary progress appropriately, and reduced-motion preferences remove shared visual transitions.

## Navigation and responsive layout

The public header offers creator discovery, people, membership information, theme switching and account access. The signed-in sidebar separates exploration, Creator Studio, account and staff destinations. Mobile workspace navigation uses a native modal dialog at 48rem or less. The browser manages initial focus, background inertness and Escape handling. Choosing a destination closes the drawer. Creator Studio keeps its contextual navigation separate from global navigation.

Staff actions, analytics and CSV exports still require backend authorization. Published posts render only the content and media returned for the current viewer. Checkout availability and billing states come from the existing APIs. Historical churn, retention and net follower growth remain unavailable, and post-fee collections do not represent payouts.

## Browser checks

Run the [frontend checks](local-development.md#run-checks), then use the isolated Playwright setup to exercise public, authenticated and authorized staff routes. The responsive checks cover 360, 390, 768, 1024 and 1440 CSS pixels. They test page overflow, theme persistence, key text-token contrast ratios, skip-link focus and modal navigation by keyboard. They support targeted accessibility verification without establishing full WCAG compliance.

For comparison screenshots, use public routes with anonymous browsers or synthetic fixtures. Store development visual evidence under the ignored `.local/phase17-visuals` directory. The [portfolio screenshot index](screenshots/README.md) contains selected owner-supplied local demonstration captures with staff identifiers masked. Keep real creator financial figures, personal information and privately authored content out of publication screenshots and test artifacts.

## Phase 17 measurements

The production build keeps route chunks for post reading, billing, media, Studio and analytics. The main JavaScript bundle measured 576.41 kB minified and 170.81 kB gzip. The pre-redesign Chrome sample measured 570.85 kB encoded without compression. The main stylesheet measured 54.62 kB minified and 11.79 kB gzip. Vite still reports the main chunk above its 500 kB advisory threshold. These sizes describe transferred assets and are not a page-speed benchmark. The editor and reporting features still use their existing route boundaries.

The responsive artwork is approximately 62 kB at its smaller size and 203 kB at its larger size. Confirmation in the production browser verifies the local file is loaded and decoded.
