// Gemini relay pinned near Tokyo (wrangler.jsonc). Google geo-blocks Render Singapore's
// egress IP since 02/12/2026 ("User location is not supported"); Japan is supported.
// Holds no Google key: the BE sends its own x-goog-api-key. PROXY_SECRET keeps it from
// being an open relay for anyone else's key.
export default {
  async fetch(req, env) {
    const url = new URL(req.url);
    if (!env.PROXY_SECRET || req.headers.get('x-proxy-secret') !== env.PROXY_SECRET) {
      return new Response('forbidden', { status: 403 });
    }
    if (req.method !== 'POST' || !/^\/v1beta\/models\/[^/]+:generateContent$/.test(url.pathname)) {
      return new Response('not found', { status: 404 });
    }
    // Fresh headers on purpose: forwarding the incoming ones would pass X-Forwarded-For
    // (Render's IP) along to Google.
    return fetch('https://generativelanguage.googleapis.com' + url.pathname + url.search, {
      method: 'POST',
      headers: {
        'content-type': 'application/json',
        'x-goog-api-key': req.headers.get('x-goog-api-key') ?? '',
      },
      body: req.body,
    });
  },
};
