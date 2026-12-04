import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';

import { Actor } from '../runs/run.models';
import { Session } from '../session/session';
import { Cast } from './cast';

/** A small round face for an actor in lists: the character's avatar, or the signed-in user's. */
@Component({
  selector: 'app-actor-face',
  changeDetection: ChangeDetectionStrategy.OnPush,
  host: { '[style.--size.px]': 'size()' },
  template: `
    @if (src(); as image) {
      <img [src]="image" [alt]="decorative() ? '' : name()" [style.border-color]="ring()" />
    } @else {
      <span class="you" role="img" [attr.aria-label]="decorative() ? null : name()" [style.border-color]="ring()">{{
        session.initials()
      }}</span>
    }
  `,
  styles: `
    :host {
      display: inline-flex;
      flex: none;
    }
    img,
    .you {
      box-sizing: border-box;
      width: var(--size);
      height: var(--size);
      border-radius: 50%;
      object-fit: cover;
      border: 2px solid var(--mat-sys-surface-container-lowest);
    }
    .you {
      display: flex;
      align-items: center;
      justify-content: center;
      background: var(--mat-sys-surface-container-highest);
      color: var(--mat-sys-on-surface);
      font-size: calc(var(--size) * 0.3);
      font-weight: 700;
    }
  `,
})
export class ActorFace {
  private readonly cast = inject(Cast);
  protected readonly session = inject(Session);

  readonly actor = input.required<Actor>();
  readonly size = input(36);
  readonly decorative = input(false);
  readonly ring = input<string | null>(null);

  protected readonly name = computed(() => this.cast.name(this.actor()));
  protected readonly src = computed(() =>
    this.actor() === 'approver' ? (this.session.github()?.avatarUrl ?? null) : this.cast.avatar(this.actor()),
  );
}
