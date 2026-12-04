import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';

import { Comparison } from '../runs/run.models';

type LineKind = 'file' | 'hunk' | 'add' | 'del' | 'ctx' | 'note';

interface DiffLine {
  kind: LineKind;
  text: string;
}

/** The change as a unified diff, file by file, from GitHub's comparison. */
@Component({
  selector: 'app-diff-viewer',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <ul class="files" aria-label="Files">
      @for (file of comparison().files; track file.filename) {
        <li>
          {{ basename(file.filename) }}
          @if (file.additions) {
            <span class="plus">+{{ file.additions }}</span>
          }
          @if (file.deletions) {
            <span class="minus">−{{ file.deletions }}</span>
          }
        </li>
      }
    </ul>
    <pre [class.wide]="wide()" tabindex="0" aria-label="Diff">@for (line of lines(); track $index) {<div [class]="line.kind">{{ line.text }}</div>}</pre>
  `,
  styles: `
    :host {
      display: flex;
      flex-direction: column;
      gap: 12px;
      min-height: 0;
    }
    .files {
      display: flex;
      flex-wrap: wrap;
      gap: 6px;
      margin: 0;
      padding: 0;
      list-style: none;
      font-size: 13px;

      li {
        padding: 2px 10px;
        border-radius: 999px;
        background: var(--mat-sys-surface-container);
      }
      .plus {
        color: var(--sf-done-strong);
      }
      .minus {
        color: var(--mat-sys-error);
      }
    }
    pre {
      margin: 0;
      overflow: auto;
      max-height: 220px;
      background: var(--sf-diff-bg);
      border-radius: 14px;
      padding: 12px 0;
      font-size: 12.5px;
      line-height: 20px;
      color: var(--sf-on-stage-faint);

      &.wide {
        max-height: none;
        flex: 1 1 auto;
      }
      div {
        padding: 0 16px;
        white-space: pre;
        min-height: 20px;
      }
      .file {
        margin-top: 8px;
        background: var(--sf-stage-raised);
        color: #fff;
        font-weight: 500;
      }
      .file:first-child {
        margin-top: 0;
      }
      .hunk {
        background: var(--sf-diff-hunk);
        color: var(--sf-on-stage-muted);
      }
      .add {
        background: var(--sf-diff-add);
        color: var(--sf-on-diff-add);
      }
      .del {
        background: var(--sf-diff-del);
        color: var(--sf-on-diff-del);
      }
      .note {
        font-style: italic;
      }
    }
  `,
})
export class DiffViewer {
  readonly comparison = input.required<Comparison>();
  /** Fill the space it is given, with no height limit. */
  readonly wide = input(false);

  protected readonly lines = computed(() => {
    const lines: DiffLine[] = [];
    for (const file of this.comparison().files) {
      const name = file.previousFilename ? `${file.previousFilename} → ${file.filename}` : file.filename;
      lines.push({ kind: 'file', text: `${name}  (${file.status})` });
      if (file.patch === null) {
        lines.push({ kind: 'note', text: 'No patch: the file is binary or its diff is too large. See it on GitHub.' });
        continue;
      }
      for (const text of file.patch.split('\n')) {
        lines.push({ kind: kindOf(text), text });
      }
    }
    return lines;
  });

  protected basename(path: string): string {
    return path.slice(path.lastIndexOf('/') + 1);
  }
}

function kindOf(line: string): LineKind {
  if (line.startsWith('@@')) {
    return 'hunk';
  }
  if (line.startsWith('+')) {
    return 'add';
  }
  if (line.startsWith('-')) {
    return 'del';
  }
  return 'ctx';
}
