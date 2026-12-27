import { Actor } from '../runs/run.models';

/** The agents that answer questions (question.Questions). */
export const ASKABLE_ACTORS = ['coder', 'security', 'standards', 'deployer'] as const satisfies readonly Actor[];
export type AskableActor = (typeof ASKABLE_ACTORS)[number];

export type QuestionStatus = 'ANSWERING' | 'ANSWERED' | 'STOPPED' | 'FAILED';

/** One question of a run's chat (question.Question). */
export interface Question {
  id: string;
  runId: string;
  seq: number;
  agent: AskableActor;
  question: string;
  status: QuestionStatus;
  /** Markdown, or why there is no answer. */
  answer: string | null;
  askedAt: string;
  answeredAt: string | null;
}

/**
 * The chat with some questions of it as they are now. The list and the stream can cross, so
 * one that has ended is never taken back to being answered.
 */
export function merge(chat: readonly Question[], changed: readonly Question[]): Question[] {
  const byId = new Map(chat.map((question) => [question.id, question]));
  for (const question of changed) {
    const known = byId.get(question.id);
    if (!known || known.status === 'ANSWERING' || question.status !== 'ANSWERING') {
      byId.set(question.id, question);
    }
  }
  return [...byId.values()].sort((a, b) => a.seq - b.seq);
}
