import { HttpClient } from '@angular/common/http';
import { Injectable, computed, inject, signal } from '@angular/core';

import { Actor, AlertKind } from '../runs/run.models';

export interface VoiceLine {
  text: string;
  src: string;
}

export interface Character {
  id: string;
  name: string;
  title: string;
  role: string;
  avatar: string;
  voice: string;
  lines: Partial<Record<AlertKind, VoiceLine[]>>;
}

interface Manifest {
  actors: Partial<Record<Actor, string>>;
  characters: Record<string, Character>;
}

/** The actors cast on the stage, in the pipeline's order. `approver` is the signed-in user. */
export const STAGE_ACTORS = ['triage', 'coder', 'security', 'standards', 'deployer', 'approver'] as const;
export type StageActor = (typeof STAGE_ACTORS)[number];

/** What each actor does, under its name on the stage. */
export const ROLE_LABELS: Record<Actor, string> = {
  triage: 'host · triage',
  pipeline: 'host',
  coder: 'coder',
  security: 'security',
  standards: 'standards',
  deployer: 'deployer',
  approver: 'approver',
};

/**
 * The cast (`agents/manifest.json`, made by `tools/media/media.py manifest`): who plays
 * each actor, their avatar, and their voice lines per alert.
 */
@Injectable({ providedIn: 'root' })
export class Cast {
  private readonly http = inject(HttpClient);
  private readonly manifest = signal<Manifest | null>(null);
  private loading = false;

  readonly ready = computed(() => this.manifest() !== null);

  load(): void {
    if (this.loading) {
      return;
    }
    this.loading = true;
    this.http.get<Manifest>('agents/manifest.json').subscribe({
      next: (manifest) => this.manifest.set(manifest),
      error: () => this.manifest.set({ actors: {}, characters: {} }),
    });
  }

  /** The character who plays an actor; none for the approver (the signed-in user). */
  of(actor: Actor): Character | null {
    const manifest = this.manifest();
    const id = manifest?.actors[actor];
    return (id && manifest?.characters[id]) || null;
  }

  name(actor: Actor): string {
    return actor === 'approver' ? 'You' : (this.of(actor)?.name ?? actor);
  }

  avatar(actor: Actor): string | null {
    return this.of(actor)?.avatar ?? null;
  }

  lines(actor: Actor, alert: AlertKind): VoiceLine[] {
    return this.of(actor)?.lines[alert] ?? [];
  }

  /** A line for an alert that already happened: the same one every time it is shown. */
  lineFor(actor: Actor, alert: AlertKind, seq: number): VoiceLine | null {
    const lines = this.lines(actor, alert);
    return lines.length ? lines[seq % lines.length] : null;
  }
}
