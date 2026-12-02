'use client';

import Link from 'next/link';
import { usePathname } from 'next/navigation';
import { NAV_ROUTES, isRouteActive } from '../lib/navigation';

/** Bottom tab bar under the xl (1280px) breakpoint. Replaces the old hamburger drawer. */
export default function MobileTabBar() {
  const pathname = usePathname();
  return (
    <nav
      aria-label="Main"
      className="fixed inset-x-0 bottom-0 z-40 grid grid-cols-5 border-t border-[#1c1c20] bg-[#09090b] px-1 pt-1.5 pb-[max(12px,env(safe-area-inset-bottom))] xl:hidden"
    >
      {NAV_ROUTES.map((route) => {
        const Icon = route.icon;
        const active = isRouteActive(route, pathname);
        return (
          <Link
            key={route.href}
            href={route.href}
            aria-current={active ? 'page' : undefined}
            className={`flex min-h-[56px] flex-col items-center justify-center gap-1 rounded-xl text-xs focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500 ${active ? 'font-semibold text-emerald-300' : 'font-medium text-zinc-400'}`}
          >
            <Icon aria-hidden="true" className="h-[22px] w-[22px]" strokeWidth={2} />
            {route.shortLabel}
          </Link>
        );
      })}
    </nav>
  );
}
