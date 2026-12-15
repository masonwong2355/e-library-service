/** The browser only talks to this origin; /api is proxied to the backend, so no CORS setup is needed. */
export default {
  output: 'standalone',
  rewrites: async () => [
    { source: '/api/:path*', destination: `${process.env.BACKEND_URL ?? 'http://localhost:8080'}/api/:path*` },
  ],
};
