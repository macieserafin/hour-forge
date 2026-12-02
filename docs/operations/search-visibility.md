# Search visibility for the public HourForge instance

## Check after deployment

Run `node deploy/seo-check.mjs https://hourforge.pl` from the repository root. It checks the first HTML,
status codes, canonical URLs, language alternates, robots directives, sitemap, structured data and social preview.
Use `curl -I` on `https://www.hourforge.pl/` to check for a single permanent redirect to `https://hourforge.pl/`.
Open both home pages in a browser and inspect the console. Check mobile LCP and CLS with PageSpeed Insights and
record the measured URL and date. Validate the first HTML in [Schema Markup Validator](https://validator.schema.org/).
Google's Software App rich result requires a real review or rating. The structured data has neither.

Probe `/`, `/en/` and `/robots.txt` from outside the server with the Googlebot, bingbot and OAI-SearchBot user agents.
Compare status codes with ordinary requests and review the matching Caddy logs. User-agent strings alone do not verify
the actual crawler. Check that unauthenticated API requests, such as `GET /api/me`, return no account data. App routes
serve the generic frontend shell, which redirects an anonymous browser to sign-in. Crawlers can fetch that shell and
read `X-Robots-Tag: noindex`; `robots.txt` blocks API crawling. Record any policy for the GPTBot training crawler
separately from access for search crawlers.

Local Lighthouse 13.7.0 mobile lab run, 2026-12-02, Polish home page served by the built image behind Caddy.
Performance 95/100, LCP 0.94 seconds, CLS 0.045. The production PageSpeed result for this change requires deployment.

## Submit and monitor

1. In [Google Search Console](https://search.google.com/search-console), open the `hourforge.pl` Domain property.
   Verify through DNS if needed. Keep verification values in the DNS provider.
2. In [Bing Webmaster Tools](https://www.bing.com/webmasters/), import the verified Google property or verify directly
   using DNS. In both consoles, submit `https://hourforge.pl/sitemap.xml` and check its processing status.
3. Use URL Inspection to test `/` and `/en/` live. Confirm that the home pages can be indexed and request indexing once.
4. Each month record the date, indexed URL count, live and indexed status for both home pages, sitemap status, and 28-day
   clicks, impressions and average position for the exact query `HourForge`. Keep any unavailable count as unknown.
   For AI search, record the platform, date and cited sources for “What is HourForge?”, “Is HourForge open source?” and
   “Is hourforge.pl the same project as the HourForge study app?” Compare those observations with the previous month.

## Public baseline on 2026-12-02

| Address | Status | Canonical header | X-Robots-Tag |
|---|---:|---|---|
| `/` | 200 | `https://hourforge.pl/` | absent |
| `/en/` | 200 | absent | absent |
| `/login` | 200 | absent | absent |
| `/privacy` | 200 | `https://hourforge.pl/privacy` | absent |
| `/robots.txt` | 200 | absent | absent |
| `/sitemap.xml` | 200 | absent | absent |
| `https://www.hourforge.pl/` | 301 to `https://hourforge.pl/` | absent | absent |
| Unknown path | 200 | absent | absent |
| `/api/me` without cookies | 401 | absent | absent |

The sitemap listed login, registration and the three legal documents. Both home pages were missing. The external
requests to `/` with all three search bot user agents received 200. Caddy logs and authenticated webmaster reports were
unavailable. The Google verification DNS record was present. Property access, Google and Bing index coverage, branded
search metrics and independent AI answers remain unknown.

## Registration measurement for owner review

| Option | Data and documentation implications |
|---|---|
| Aggregate server counters | Counts visits and registrations with no browser ID or cookies. Does not attribute a registration to a given visit. Review what the reverse proxy already logs, and document the new counts and retention if adopted. |
| Source parameter at registration | A campaign parameter can tie a registration to a source. If linked to an account, document the purpose, fields and retention in the privacy policy. Review subprocessors if any external service handles the data. |
| Search Console and Bing only | Their search reports measure visibility and clicks. HourForge adds no conversion data collection or subprocessors. |

Owner decision pending.

## Refresh the product images

From `frontend`, run `npm run test:e2e -- --config=playwright.screenshots.config.ts` with Docker and JDK 21 available.
This uses the disposable Playwright test database and synthetic demo accounts, teams and work entries.
Review the generated WebP files in `frontend/public/screenshots/` and the 1200×630 `hourforge-preview.png` before publishing.
