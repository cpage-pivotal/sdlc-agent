import { describe, expect, it } from 'vitest';

import { parseMarkdown } from './markdown';
import { Agent, addressed, suggestions } from './mention';
import { Question, merge } from './question.models';

const agents: Agent[] = [
  { actor: 'coder', name: 'DaShaun', role: 'coder', unavailable: null },
  { actor: 'security', name: 'David', role: 'security', unavailable: null },
  { actor: 'standards', name: 'Kirti', role: 'standards', unavailable: null },
];

function question(id: string, seq: number, status: Question['status']): Question {
  return {
    id, seq, status, runId: 'r', agent: 'standards', question: 'Why?', answer: null, askedAt: '', answeredAt: null,
  };
}

describe('who a question is for', () => {
  it('is the agent it names, whose name is left out of the question', () => {
    expect(addressed('@Kirti What triggered NG-DI-002?', agents)).toEqual({
      agent: agents[2], text: 'What triggered NG-DI-002?', several: false,
    });
    expect(addressed('  @kirti, where?', agents).text).toBe('where?');
    expect(addressed('Why a filter, @DaShaun?', agents)).toMatchObject({
      agent: agents[0], text: 'Why a filter, @DaShaun?',
    });
  });

  it('is nobody without exactly one name', () => {
    expect(addressed('What happened?', agents).agent).toBeNull();
    expect(addressed('@Kirtis what?', agents).agent).toBeNull();
    expect(addressed('mail kirti@Kirti.example', agents).agent).toBeNull();
    expect(addressed('@Kirti and @David, why?', agents)).toMatchObject({ agent: null, several: true });
  });

  it('is suggested from an @ on', () => {
    expect(suggestions('@', agents)).toHaveLength(3);
    expect(suggestions('@da', agents).map((a) => a.name)).toEqual(['DaShaun', 'David']);
    expect(suggestions('@Kirti ', agents)).toEqual([]);
    expect(suggestions('what', agents)).toEqual([]);
  });
});

describe('the chat', () => {
  it('keeps its order, and never takes an answer back', () => {
    const chat = merge([question('b', 2, 'ANSWERED')], [question('a', 1, 'ANSWERING'), question('b', 2, 'ANSWERING')]);
    expect(chat.map((q) => [q.id, q.status])).toEqual([['a', 'ANSWERING'], ['b', 'ANSWERED']]);
    expect(merge(chat, [question('a', 1, 'STOPPED')])[0].status).toBe('STOPPED');
  });
});

describe('an answer', () => {
  it('is paragraphs, lists and code', () => {
    expect(parseMarkdown('In `A.ts`, **line 3**:\n\n- one\n- two\n  more\n\n```ts\nconst a = 1;\n```\nDone')).toEqual([
      {
        type: 'paragraph',
        content: [
          { type: 'text', text: 'In ' },
          { type: 'code', text: 'A.ts' },
          { type: 'text', text: ', ' },
          { type: 'strong', text: 'line 3' },
          { type: 'text', text: ':' },
        ],
      },
      {
        type: 'list',
        ordered: false,
        items: [
          [{ type: 'text', text: 'one' }],
          [{ type: 'text', text: 'two' }, { type: 'text', text: ' more' }],
        ],
      },
      { type: 'code', text: 'const a = 1;' },
      { type: 'paragraph', content: [{ type: 'text', text: 'Done' }] },
    ]);
  });

  it('can hold a table', () => {
    const text = (value: string) => [{ type: 'text', text: value }];
    expect(parseMarkdown('Apps:\n| App | Memory |\n|---|:-:|\n| shop | 1G |\n| cart |\n\nThat is all')).toEqual([
      { type: 'paragraph', content: text('Apps:') },
      { type: 'table', head: [text('App'), text('Memory')], rows: [[text('shop'), text('1G')], [text('cart'), []]] },
      { type: 'paragraph', content: text('That is all') },
    ]);
  });

  it('keeps markup it does not know as text', () => {
    expect(parseMarkdown('<img src=x onerror=alert(1)>')).toEqual([
      { type: 'paragraph', content: [{ type: 'text', text: '<img src=x onerror=alert(1)>' }] },
    ]);
  });
});
