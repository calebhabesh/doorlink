/** @type {import('next').NextConfig} */
const nextConfig = {
    output: 'standalone',
    // Private household dashboard; the middleware sets the same header on the routes it handles.
    async headers() {
        return [{ source: '/:path*', headers: [{ key: 'X-Robots-Tag', value: 'noindex, nofollow, noarchive' }] }];
    },
    // Event Log and Calendar were merged into Activity.
    async redirects() {
        return [
            { source: '/events', destination: '/activity', permanent: false },
            { source: '/calendar', destination: '/activity', permanent: false },
        ];
    },
    images: {
        remotePatterns: [
            {
                protocol: 'http',
                hostname: 'localhost',
                port: '9000',
                pathname: '/doorbell-images/**',
            },
        ],
    },
};

export default nextConfig;
