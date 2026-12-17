import {
  House,
  CalendarDays,
  Activity,
  SlidersVertical,
  Users,
  type LucideIcon,
} from 'lucide-react';

export interface NavRoute {
  label: string;
  /** Label under the icon in the mobile tab bar. */
  shortLabel: string;
  href: string;
  icon: LucideIcon;
  /** Line under the page title in the desktop header. Home shows the date and time instead. */
  description?: string;
}

export const NAV_ROUTES: NavRoute[] = [
  { label: 'Home', shortLabel: 'Home', href: '/', icon: House },
  {
    label: 'Activity',
    shortLabel: 'Activity',
    href: '/activity',
    icon: CalendarDays,
    description: 'Every visit, grouped by day. Event Log and Calendar in one place.',
  },
  {
    label: 'System Health',
    shortLabel: 'Health',
    href: '/health',
    icon: Activity,
    description: 'Gateway services and what the doorbell last reported.',
  },
  {
    label: 'Household',
    shortLabel: 'Household',
    href: '/household',
    icon: Users,
    description: 'Who can open this dashboard.',
  },
  {
    label: 'Settings',
    shortLabel: 'Settings',
    href: '/settings',
    icon: SlidersVertical,
    description: 'How much space photos and recordings may use.',
  },
];

/** `/visits/<sessionId>`: the full-page visit view. */
export function visitIdFromPath(pathname: string): string | null {
  const match = /^\/visits\/([^/]+)\/?$/.exec(pathname);
  return match ? decodeURIComponent(match[1]) : null;
}

export function isRouteActive(route: NavRoute, pathname: string): boolean {
  if (route.href === '/') return pathname === '/';
  // A visit page sits under Activity in the navigation.
  if (route.href === '/activity' && visitIdFromPath(pathname) !== null) return true;
  return pathname === route.href || pathname.startsWith(`${route.href}/`);
}

export function getRouteByPathname(pathname: string): NavRoute {
  return NAV_ROUTES.find((route) => isRouteActive(route, pathname)) ?? NAV_ROUTES[0];
}
