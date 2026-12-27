import { AskableActor } from './question.models';

/** An agent as it can be asked. */
export interface Agent {
  actor: AskableActor;
  name: string;
  role: string;
  /** Why it can't be asked now, or null. */
  unavailable: string | null;
}

/** Who a draft is for, and the question without its leading `@name`. */
export interface Addressed {
  agent: Agent | null;
  text: string;
  /** More than one agent is named. */
  several: boolean;
}

export function addressed(draft: string, agents: readonly Agent[]): Addressed {
  const text = draft.trim();
  const named = agents.filter((agent) => mentions(text, agent.name));
  const agent = named.length === 1 ? named[0] : null;
  const leading = agent && text.toLowerCase().startsWith(`@${agent.name.toLowerCase()}`);
  return {
    agent,
    text: agent && leading ? text.slice(agent.name.length + 1).replace(/^[\s,:]+/, '') : text,
    several: named.length > 1,
  };
}

/** The agents a draft that is just an `@` and the start of a name may mean. */
export function suggestions(draft: string, agents: readonly Agent[]): Agent[] {
  const start = /^\s*@(\S*)$/.exec(draft);
  return start ? agents.filter((agent) => agent.name.toLowerCase().startsWith(start[1].toLowerCase())) : [];
}

export function mentions(text: string, name: string): boolean {
  const escaped = name.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  return new RegExp(`(^|\\s)@${escaped}(?![\\w])`, 'i').test(text);
}
