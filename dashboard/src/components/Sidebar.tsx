'use client';

import { usePathname } from 'next/navigation';
import Link from 'next/link';
import { LogOut } from 'lucide-react';
import LogoIcon from './LogoIcon';
import { ConnectionLine } from './ConnectionStatus';
import { NAV_ROUTES, isRouteActive } from '../lib/navigation';
import { useSignOut } from '../lib/useSignOut';

const itemClass = 'flex h-11 items-center gap-3 rounded-xl px-3 text-[15px] transition-colors focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500';

/** Desktop sidebar. Its 88px logo cell shares a bottom border with the page header. */
export default function Sidebar() {
  const pathname = usePathname();
  const signOut = useSignOut();

  return (
    <nav aria-label="Main" className="flex h-full w-full flex-col gap-7 border-r border-[#1f1f23] bg-[#09090b] px-4 pb-6">
      <Link
        href="/"
        className="-mx-4 flex h-[88px] shrink-0 items-center gap-2.5 border-b border-[#1f1f23] px-6 text-zinc-100 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-inset focus-visible:ring-emerald-500"
      >
        <LogoIcon className="h-[34px] w-[34px]" />
        <span className="text-[22px] font-semibold tracking-[-0.02em]">Doorlink</span>
      </Link>

      <div className="flex flex-col gap-1">
        {NAV_ROUTES.map((route) => {
          const Icon = route.icon;
          const active = isRouteActive(route, pathname);
          return (
            <Link
              key={route.href}
              href={route.href}
              aria-current={active ? 'page' : undefined}
              className={`${itemClass} ${active
                ? 'bg-emerald-400/10 font-semibold text-emerald-300'
                : 'font-medium text-zinc-400 hover:bg-zinc-900 hover:text-zinc-100'}`}
            >
              <Icon aria-hidden="true" className="h-[18px] w-[18px] shrink-0" strokeWidth={2} />
              {route.label}
            </Link>
          );
        })}
      </div>

      <div className="mt-auto">
        <ConnectionLine />
      </div>

      <button
        type="button"
        onClick={() => void signOut()}
        className={`${itemClass} font-medium text-zinc-400 hover:bg-zinc-900 hover:text-zinc-100`}
      >
        <LogOut aria-hidden="true" className="h-[18px] w-[18px] shrink-0" strokeWidth={2} />
        Sign out
      </button>
    </nav>
  );
}
