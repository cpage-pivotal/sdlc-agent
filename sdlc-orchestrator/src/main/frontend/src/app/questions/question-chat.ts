import {
  ChangeDetectionStrategy,
  Component,
  DestroyRef,
  ElementRef,
  computed,
  effect,
  inject,
  input,
  signal,
  viewChild,
} from '@angular/core';
import { NgTemplateOutlet } from '@angular/common';
import { MatAutocompleteModule } from '@angular/material/autocomplete';
import { MatButtonModule } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInputModule } from '@angular/material/input';

import { ActorFace } from '../cast/actor-face';
import { Cast, ROLE_LABELS } from '../cast/cast';
import { FINAL_STATUSES } from '../runs/run.models';
import { problemOf } from '../shared/problem';
import { RunStore } from '../theater/run-store';
import { parseMarkdown } from './markdown';
import { Agent, addressed, mentions, suggestions } from './mention';
import { ASKABLE_ACTORS, Question } from './question.models';
import { QuestionsApi } from './questions-api';

/** How often a chat is read again while an answer is due and the run's stream has ended. */
const POLL_MS = 3_000;

/**
 * The run's chat: S.A.N.T.A. asks an agent for the run's owner, and the agent's answer
 * comes under the question. Nothing of it is in the run's log, or on its stage.
 */
@Component({
  selector: 'app-question-chat',
  changeDetection: ChangeDetectionStrategy.OnPush,
  imports: [ActorFace, MatAutocompleteModule, MatButtonModule, MatFormFieldModule, MatInputModule, NgTemplateOutlet],
  templateUrl: './question-chat.html',
  styleUrl: './question-chat.scss',
})
export class QuestionChat {
  private readonly api = inject(QuestionsApi);
  private readonly cast = inject(Cast);
  protected readonly store = inject(RunStore);

  readonly runId = input.required<string>();

  protected readonly draft = signal('');
  protected readonly sending = signal(false);
  protected readonly error = signal<string | null>(null);
  private readonly stopping = signal<ReadonlySet<string>>(new Set());

  private readonly field = viewChild<ElementRef<HTMLTextAreaElement>>('field');
  private readonly thread = viewChild<ElementRef<HTMLElement>>('thread');

  protected readonly host = computed(() => this.cast.name('pipeline'));
  protected readonly over = computed(() => FINAL_STATUSES.includes(this.store.status() ?? 'RUNNING'));

  protected readonly agents = computed<Agent[]>(() => {
    const state = this.store.state();
    const busy = new Set(this.store.questions().filter((q) => q.status === 'ANSWERING').map((q) => q.agent));
    return ASKABLE_ACTORS.map((actor) => ({
      actor,
      name: this.cast.name(actor),
      role: ROLE_LABELS[actor],
      unavailable: busy.has(actor)
        ? 'still answering'
        : actor !== 'deployer' && !state.actors[actor].since
          ? "hasn't worked on this run yet"
          : null,
    }));
  });

  protected readonly suggested = computed(() => suggestions(this.draft(), this.agents()));
  protected readonly to = computed(() => addressed(this.draft(), this.agents()));

  protected readonly rows = computed(() =>
    this.store.questions().map((question) => {
      const name = this.cast.name(question.agent);
      return {
        question,
        name,
        mention: mentions(question.question, name) ? null : `@${name}`,
        answer: question.status === 'ANSWERED' ? parseMarkdown(question.answer ?? '') : [],
        stopping: this.stopping().has(question.id),
      };
    }),
  );

  constructor() {
    // The newest question is the one to read, from its start: an answer can be longer than the chat
    effect(() => {
      this.rows();
      const thread = this.thread()?.nativeElement;
      if (thread) {
        requestAnimationFrame(() => {
          const asked = [...thread.querySelectorAll('.asked')].at(-1);
          if (asked) {
            thread.scrollTop += asked.getBoundingClientRect().top - thread.getBoundingClientRect().top;
          }
        });
      }
    });
    const timer = setInterval(() => {
      if (!this.store.streaming() && this.store.questions().some((q) => q.status === 'ANSWERING')) {
        this.store.loadQuestions();
      }
    }, POLL_MS);
    inject(DestroyRef).onDestroy(() => clearInterval(timer));
  }

  protected mention(agent: Agent): void {
    const { text } = this.to();
    this.draft.set(`@${agent.name} ${text.startsWith('@') ? '' : text}`);
    this.error.set(null);
    this.field()?.nativeElement.focus();
  }

  protected type(value: string): void {
    this.draft.set(value);
    this.error.set(null);
  }

  protected enter(event: Event, choosing: boolean): void {
    // Shift+Enter is a new line, and an open list takes Enter for its choice
    if (choosing || (event as KeyboardEvent).shiftKey || (event as KeyboardEvent).isComposing) {
      return;
    }
    event.preventDefault();
    this.send();
  }

  protected send(): void {
    if (this.sending()) {
      return;
    }
    const { agent, text, several } = this.to();
    if (!agent) {
      this.error.set(several ? 'Ask one agent at a time.' : `Start with @ and a name: ${this.names()}.`);
      return;
    }
    if (!text) {
      this.error.set(`What should ${agent.name} answer?`);
      return;
    }
    if (agent.unavailable) {
      this.error.set(`${agent.name} ${agent.unavailable === 'still answering' ? 'is still answering' : agent.unavailable}.`);
      return;
    }
    this.sending.set(true);
    this.error.set(null);
    this.api.ask(this.runId(), agent.actor, text).subscribe({
      next: (question: Question) => {
        this.sending.set(false);
        this.store.mergeQuestions([question]);
        // Ready for a follow-up to the same agent
        this.draft.set(`@${agent.name} `);
      },
      error: (error) => {
        this.sending.set(false);
        this.error.set(problemOf(error).detail);
      },
    });
  }

  protected stop(question: Question): void {
    this.stopping.update((ids) => new Set(ids).add(question.id));
    this.api.stop(this.runId(), question.id).subscribe({
      error: (error) => {
        this.stopping.update((ids) => new Set([...ids].filter((id) => id !== question.id)));
        this.error.set(problemOf(error).detail);
      },
    });
  }

  private names(): string {
    return this.agents()
      .map((agent) => agent.name)
      .join(', ');
  }
}
