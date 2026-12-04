import { DOCUMENT } from '@angular/common';
import { Injectable, inject, signal } from '@angular/core';

import { Actor, AlertKind } from '../runs/run.models';
import { Cast, VoiceLine } from './cast';

export interface Speech {
  seq: number;
  actor: Actor;
  alert: AlertKind;
  text: string;
}

interface Queued extends Speech {
  src: string;
}

const MUTED_KEY = 'sdlc.voice.muted';

/** How long a line stays on screen when it is not heard: muted, or audio not unlocked yet. */
const READING_MS_PER_CHAR = 55;
const MIN_READING_MS = 3000;
const LINGER_MS = 700;

/**
 * Plays the cast's prerendered voice lines for a run's alerts, one at a time, and says
 * who is speaking and what (the stage's speech bubble). For each character and alert it
 * picks a line at random, never the one it picked last (a shuffle bag).
 *
 * Browsers play sound only after the user has interacted with the page: until then, and
 * while muted, lines are shown and not heard.
 */
@Injectable({ providedIn: 'root' })
export class VoiceAlerts {
  private readonly cast = inject(Cast);
  private readonly document = inject(DOCUMENT);

  readonly muted = signal(this.storedMuted());
  readonly speaking = signal<Speech | null>(null);
  /** The line picked for each alert heard here, by its place in the run's log. */
  readonly spoken = signal<ReadonlyMap<number, VoiceLine>>(new Map());

  private readonly queue: Queued[] = [];
  private readonly bags = new Map<string, number[]>();
  private readonly last = new Map<string, number>();
  private unlocked = false;
  private audio: HTMLAudioElement | null = null;
  private timer: ReturnType<typeof setTimeout> | null = null;
  private current: Queued | null = null;

  constructor() {
    const unlock = () => {
      this.unlocked = true;
      this.document.removeEventListener('pointerdown', unlock, true);
      this.document.removeEventListener('keydown', unlock, true);
    };
    this.document.addEventListener('pointerdown', unlock, true);
    this.document.addEventListener('keydown', unlock, true);
  }

  toggleMute(): void {
    const muted = !this.muted();
    this.muted.set(muted);
    try {
      localStorage.setItem(MUTED_KEY, String(muted));
    } catch {
      // private mode: not remembered
    }
    if (muted && this.audio) {
      this.audio.pause();
      this.finish();
    }
  }

  /** Queues an alert that just happened, to be said. */
  announce(seq: number, actor: Actor, alert: AlertKind): void {
    const line = this.pick(actor, alert);
    if (!line) {
      return;
    }
    this.spoken.update((spoken) => new Map(spoken).set(seq, line));
    this.queue.push({ seq, actor, alert, text: line.text, src: line.src });
    if (!this.current) {
      this.next();
    }
  }

  /** Stops speaking and forgets what was queued: the page that announced went away. */
  reset(): void {
    this.queue.length = 0;
    this.audio?.pause();
    this.clearTimer();
    this.current = null;
    this.speaking.set(null);
    this.spoken.set(new Map());
  }

  private next(): void {
    const speech = this.queue.shift();
    this.current = speech ?? null;
    if (!speech) {
      this.speaking.set(null);
      return;
    }
    this.speaking.set({ seq: speech.seq, actor: speech.actor, alert: speech.alert, text: speech.text });
    if (this.muted() || !this.unlocked) {
      this.showFor(Math.max(MIN_READING_MS, speech.text.length * READING_MS_PER_CHAR));
      return;
    }
    const audio = this.audio ?? (this.audio = new Audio());
    audio.onended = () => this.showFor(LINGER_MS);
    audio.onerror = () => this.showFor(MIN_READING_MS);
    audio.src = speech.src;
    audio.play().catch(() => this.showFor(Math.max(MIN_READING_MS, speech.text.length * READING_MS_PER_CHAR)));
  }

  private showFor(ms: number): void {
    this.clearTimer();
    this.timer = setTimeout(() => this.finish(), ms);
  }

  private finish(): void {
    this.clearTimer();
    this.current = null;
    this.next();
  }

  private clearTimer(): void {
    if (this.timer) {
      clearTimeout(this.timer);
      this.timer = null;
    }
  }

  private pick(actor: Actor, alert: AlertKind): VoiceLine | null {
    const lines = this.cast.lines(actor, alert);
    if (lines.length === 0) {
      return null;
    }
    const key = `${this.cast.of(actor)?.id}:${alert}`;
    let bag = this.bags.get(key);
    if (!bag || bag.length === 0) {
      bag = shuffle(lines.map((_, index) => index));
      // a new bag never starts with the line said last
      if (bag.length > 1 && bag[0] === this.last.get(key)) {
        bag.push(bag.shift()!);
      }
      this.bags.set(key, bag);
    }
    const index = bag.shift()!;
    this.last.set(key, index);
    return lines[index];
  }

  private storedMuted(): boolean {
    try {
      return localStorage.getItem(MUTED_KEY) === 'true';
    } catch {
      return false;
    }
  }
}

function shuffle<T>(items: T[]): T[] {
  for (let i = items.length - 1; i > 0; i--) {
    const j = Math.floor(Math.random() * (i + 1));
    [items[i], items[j]] = [items[j], items[i]];
  }
  return items;
}
