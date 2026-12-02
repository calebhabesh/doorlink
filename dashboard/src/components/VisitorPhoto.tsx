'use client';

/**
 * VisitorPhoto: one visitor photo, cleaned when the gateway has a cleaned copy.
 *
 * It fills its parent (absolute fill, object-cover), so the parent must be
 * `position: relative` and sized; size thumbnails in their wrappers. It keeps
 * the `.visitor-photo` mirror class.
 *
 * The gateway removes the camera's stripes and grain in the background, within
 * about a minute of a photo arriving. Until then this shows the original; when the
 * cleaned copy arrives (through the session-update stream) it loads it behind
 * the scenes and fades it in over the original, never showing a blank frame.
 *
 * Props:
 * - imageKey: the original photo's media key (VisitorPress.imageKey).
 * - cleanImageKey: the cleaned copy's key (VisitorPress.cleanImageKey).
 *   null or undefined until it is ready; equal to imageKey when the photo
 *   needed no cleanup.
 * - alt: alt text.
 * - className: extra classes for the image layers, e.g. a hover zoom.
 * - priority: load eagerly; use it for the main photo on a page.
 * - showOriginalToggle: adds a "Show original" / "Show cleaned" button when a
 *   cleaned copy differs from the original. Do not use it inside a clickable
 *   thumbnail: a button cannot nest in a button.
 * - toggleClassName: the button's position classes, replacing the default
 *   "bottom-4 left-4", e.g. "bottom-4 right-4".
 * - onLoad: called the first time any version of the photo finishes loading.
 */

import Image from 'next/image';
import { useEffect, useState } from 'react';
import { isImageKeyCached, markImageKeyCached } from '../lib/visitorSessions';

const MEDIA_BASE_URL = '/api/events/media';
const FADE_MS = 300;

interface VisitorPhotoProps {
  imageKey: string;
  cleanImageKey?: string | null;
  alt: string;
  className?: string;
  priority?: boolean;
  showOriginalToggle?: boolean;
  toggleClassName?: string;
  onLoad?: () => void;
}

export default function VisitorPhoto({
  imageKey,
  cleanImageKey,
  alt,
  className = '',
  priority = false,
  showOriginalToggle = false,
  toggleClassName = 'bottom-4 left-4',
  onLoad,
}: VisitorPhotoProps) {
  const hasCleaned = Boolean(cleanImageKey && cleanImageKey !== imageKey);
  const [showOriginal, setShowOriginal] = useState(false);
  const wanted = hasCleaned && !showOriginal ? cleanImageKey! : imageKey;

  // `shown` has loaded and is on screen; `arriving` has loaded and is fading
  // in over it. Both reset when the component is given a different photo.
  const [photo, setPhoto] = useState(imageKey);
  const [shown, setShown] = useState<string | null>(() => (isImageKeyCached(wanted) ? wanted : null));
  const [arriving, setArriving] = useState<string | null>(null);
  if (photo !== imageKey) {
    const fresh = hasCleaned ? cleanImageKey! : imageKey;
    setPhoto(imageKey);
    setShowOriginal(false);
    setShown(isImageKeyCached(fresh) ? fresh : null);
    setArriving(null);
  }

  useEffect(() => {
    if (!arriving) return;
    const timer = window.setTimeout(() => {
      setShown(arriving);
      setArriving(null);
    }, FADE_MS);
    return () => window.clearTimeout(timer);
  }, [arriving]);

  const layers = shown && shown !== wanted ? [shown, wanted] : [wanted];

  return (
    <>
      {layers.map((key) => {
        const visible = key === shown || key === arriving;
        const handleLoad = key === wanted && key !== shown
          ? () => {
              markImageKeyCached(key);
              if (shown) setArriving(key);
              else setShown(key);
              onLoad?.();
            }
          : undefined;
        return (
          <Image
            key={key}
            src={`${MEDIA_BASE_URL}/${key}`}
            alt={alt}
            fill
            unoptimized
            priority={priority}
            onLoad={handleLoad}
            className={`visitor-photo object-cover transition-opacity duration-300 ${visible ? 'opacity-100' : 'opacity-0'} ${className}`}
          />
        );
      })}
      {showOriginalToggle && hasCleaned && (
        <button
          type="button"
          aria-pressed={showOriginal}
          title="The gateway removed the camera's stripes and grain from this photo"
          onClick={(event) => {
            event.stopPropagation();
            setShowOriginal((value) => !value);
          }}
          className={`absolute ${toggleClassName} h-[30px] rounded-full bg-[rgba(9,9,11,0.72)] px-3 text-xs font-semibold text-zinc-200 backdrop-blur hover:text-white focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-emerald-500`}
        >
          {showOriginal ? 'Show cleaned' : 'Show original'}
        </button>
      )}
    </>
  );
}
