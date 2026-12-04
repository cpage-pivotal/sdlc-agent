// `npm start` (ng serve on :4200) against the orchestrator on :8080, or the mock (`npm run mock`).
const target = process.env.SDLC_API ?? 'http://localhost:8080';
const backend = { target, secure: false, changeOrigin: false };

export default {
  '/api': backend,
  '/auth': backend,
  '/oauth2': backend,
  '/login': backend,
  '/logout': backend,
};
