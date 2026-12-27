/** The Markdown an agent answers with, as far as a chat shows it. Anything else stays text. */
export type Block =
  | { type: 'paragraph'; content: Inline[] }
  | { type: 'list'; ordered: boolean; items: Inline[][] }
  | { type: 'table'; head: Inline[][]; rows: Inline[][][] }
  | { type: 'code'; text: string };

export interface Inline {
  type: 'text' | 'strong' | 'code';
  text: string;
}

const FENCE = /^\s*```/;
const ITEM = /^\s*(?:[-*+]|(\d+)[.)])\s+(.*)$/;
const DIVIDER = /^\s*\|?\s*:?-+:?\s*(\|\s*:?-+:?\s*)*\|?\s*$/;
const HEADING = /^#{1,6}\s+(.*)$/;

/** Parsed to blocks that a template draws, so that no markup of the answer's is ever trusted. */
export function parseMarkdown(source: string): Block[] {
  const blocks: Block[] = [];
  const lines = source.replace(/\r\n?/g, '\n').split('\n');
  let paragraph: string[] = [];
  let open: Extract<Block, { type: 'list' }> | null = null;
  const flush = () => {
    if (paragraph.length) {
      blocks.push({ type: 'paragraph', content: inline(paragraph.join('\n')) });
      paragraph = [];
    }
  };
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i];
    if (FENCE.test(line)) {
      flush();
      open = null;
      const code: string[] = [];
      while (++i < lines.length && !FENCE.test(lines[i])) {
        code.push(lines[i]);
      }
      blocks.push({ type: 'code', text: code.join('\n') });
      continue;
    }
    if (!line.trim()) {
      flush();
      open = null;
      continue;
    }
    if (line.includes('|') && lines[i + 1]?.includes('-') && DIVIDER.test(lines[i + 1] ?? '')) {
      flush();
      open = null;
      const head = cells(line);
      const rows: Inline[][][] = [];
      i++;
      while (i + 1 < lines.length && lines[i + 1].includes('|')) {
        const row = cells(lines[++i]);
        rows.push(head.map((_, column) => row[column] ?? []));
      }
      blocks.push({ type: 'table', head, rows });
      continue;
    }
    const item = ITEM.exec(line);
    if (item) {
      flush();
      const ordered = item[1] !== undefined;
      if (!open || open.ordered !== ordered) {
        open = { type: 'list', ordered, items: [] };
        blocks.push(open);
      }
      open.items.push(inline(item[2]));
      continue;
    }
    if (open && /^\s+/.test(line)) {
      open.items[open.items.length - 1].push(...inline(` ${line.trim()}`));
      continue;
    }
    open = null;
    const heading = HEADING.exec(line);
    if (heading) {
      flush();
      blocks.push({ type: 'paragraph', content: [{ type: 'strong', text: heading[1] }] });
      continue;
    }
    paragraph.push(line);
  }
  flush();
  return blocks;
}

function cells(line: string): Inline[][] {
  return line
    .trim()
    .replace(/^\||\|$/g, '')
    .split('|')
    .map((cell) => inline(cell.trim()));
}

function inline(text: string): Inline[] {
  return text
    .split(/(`[^`\n]+`|\*\*[^*\n]+\*\*)/)
    .filter((part) => part !== '')
    .map((part): Inline => {
      if (part.length > 2 && part.startsWith('`') && part.endsWith('`')) {
        return { type: 'code', text: part.slice(1, -1) };
      }
      if (part.length > 4 && part.startsWith('**') && part.endsWith('**')) {
        return { type: 'strong', text: part.slice(2, -2) };
      }
      return { type: 'text', text: part };
    });
}
