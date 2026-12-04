# Cairn Marketing Site — Agent Notes

The public website for the **hosted** Cairn service: home, pricing, privacy and terms. Self-hosted Cairn doesn't use
it. There, `/` is the web app's `RootRedirect` (to `/reads` or `/login`), and nothing here is built or shipped.

## How it's served

The site shares the app's hostname. Cloudflare proxies the hostname, and this project deploys as a Worker with
**static assets only** (no script), attached to routes for the site's own paths (`wrangler.toml`). Every other path
(`/login`, `/reads`, `/api/*`, `/health/*`, `/assets/*`, `/favicon.png`) goes through Cloudflare to the origin server
as before. Static-asset requests are free and unlimited, so app and API traffic never run a Worker.

- **Adding a page means adding its route to `wrangler.toml`.** Otherwise the request falls through to the web app,
  whose catch-all sends it to `/login`.
- Route matching includes the query string, so the `/` route misses `/?utm_source=x`. The hosted Caddy
  (`infrastructure/docker/prod/Caddyfile`) redirects `/` with a query string to bare `/`. Other pages' routes end in
  `*`, so they match with or without a query string.
- Astro emits assets to `/_astro/` (the web app uses `/assets/`), and `build.format: 'file'` emits `pricing.html`,
  which Cloudflare serves at `/pricing`.
- Signed-in visitors on `/` go straight to `/reads`. An inline script in `src/pages/index.astro` checks
  `@cairn:access_token` in localStorage (shared with the web app because it's the same origin), the same check as
  `RootRedirect`. Other pages don't redirect.
- Links into the app: `/login` and `/login?mode=register` (opens the Register tab).

## Layout

Astro, static output. Standalone npm project with its own `package-lock.json`, deliberately **not** a member of the
root workspace, so the web and selfhost images are unaffected.

- `src/layouts/Base.astro`: head, header, footer for every page. `Legal.astro` wraps the Markdown legal pages.
- `src/pages/`: `index.astro`, `pricing.astro`, `privacy.md`, `terms.md`
- `src/styles/global.css`: all styles. `colors.css` is generated from [design/tokens](/design/tokens/README.md);
  never hardcode a color.

The privacy policy and terms are drafts with `[bracketed]` placeholders (operator name, contact email, hosting
provider, jurisdiction, date). They need filling in and a legal review before launch.

## Commands

From `apps/site`: `npm ci`, `npm run dev`, `npm run build` (`astro check` then `astro build`), `npm run preview`,
`npm run deploy` (`wrangler deploy`).

## Deploy

`.github/workflows/site.yml` builds on pull requests and deploys on `main`. It needs the repository secrets
`CLOUDFLARE_API_TOKEN` (permissions: Workers Scripts Edit, Workers Routes Edit for the zone) and
`CLOUDFLARE_ACCOUNT_ID`. The routes need the hostname's zone on Cloudflare, with its DNS record proxied (orange
cloud). See [docs/DEPLOYMENT.md](/docs/DEPLOYMENT.md#marketing-site).
