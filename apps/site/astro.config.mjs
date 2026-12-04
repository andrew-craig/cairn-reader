import { defineConfig } from 'astro/config';

// Static output only: the build is uploaded as Cloudflare Worker static assets.
// `format: 'file'` emits /pricing.html (not /pricing/index.html), which the
// Worker serves at /pricing; see wrangler.toml for the routes it answers.
export default defineConfig({
  build: { format: 'file' },
  trailingSlash: 'never',
});
